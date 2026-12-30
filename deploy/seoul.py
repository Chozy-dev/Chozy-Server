"""Render the private staging CloudFormation stack to stdout. No AWS calls."""
import json
from pathlib import Path

resources, outputs = {}, {}
tag = [{"Key": "Project", "Value": "Chozy"}]
parameters = {
    "Image": {"Type": "AWS::SSM::Parameter::Value<AWS::EC2::Image::Id>",
              "Default": "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"},
    "ExistingGitHubProvider": {"Type": "String", "Default": "",
        "AllowedPattern": r"^$|^arn:aws:iam::[0-9]{12}:oidc-provider/token\.actions\.githubusercontent\.com$"},
    "Origin": {"Type": "String", "AllowedPattern": r"https://[a-zA-Z0-9.-]+(:[0-9]+)?|http://localhost:[0-9]+"},
}


def ref(key):
    return {"Ref": key}


def attr(key, name="Arn"):
    return {"Fn::GetAtt": [key, name]}


def sub(value):
    return {"Fn::Sub": value}


def add(key, kind, **props):
    resources[key] = {"Type": "AWS::" + kind, "Properties": props}
    return ref(key)


def policy(actions, targets):
    return {"Effect": "Allow", "Action": actions.split(), "Resource": targets}


def role(name, trust, grants):
    return add(name, "IAM::Role", Tags=tag,
               AssumeRolePolicyDocument={"Version": "2012-10-17", "Statement": [trust]},
               Policies=[{"PolicyName": "ChozyStaging", "PolicyDocument": {
                   "Version": "2012-10-17", "Statement": grants}}])


vpc = add("Network", "EC2::VPC", CidrBlock="10.82.0.0/16", EnableDnsSupport=True,
          EnableDnsHostnames=True, Tags=tag)
igw = add("Gateway", "EC2::InternetGateway", Tags=tag)
add("Attach", "EC2::VPCGatewayAttachment", VpcId=vpc, InternetGatewayId=igw)
for n, name in enumerate(("App", "DbOne", "DbTwo")):
    add(name, "EC2::Subnet", VpcId=vpc, Tags=tag, MapPublicIpOnLaunch=False,
        CidrBlock=f"10.82.{n}.0/24", AvailabilityZone={"Fn::Select": [n // 2, {"Fn::GetAZs": ""}]})
routes = add("Routes", "EC2::RouteTable", VpcId=vpc, Tags=tag)
add("Internet", "EC2::Route", RouteTableId=routes, DestinationCidrBlock="0.0.0.0/0", GatewayId=igw)
resources["Internet"]["DependsOn"] = "Attach"
add("RouteLink", "EC2::SubnetRouteTableAssociation", RouteTableId=routes, SubnetId=ref("App"))
dbsg = add("DbGroup", "EC2::SecurityGroup", GroupDescription="Postgres from Chozy only",
           VpcId=vpc, Tags=tag, SecurityGroupEgress=[
               dict(IpProtocol="tcp", FromPort=443, ToPort=443, CidrIp="127.0.0.1/32")])
sg = add("AppGroup", "EC2::SecurityGroup", GroupDescription="No ingress", VpcId=vpc,
         Tags=tag, SecurityGroupEgress=[
             dict(IpProtocol="tcp", FromPort=443, ToPort=443, CidrIp="0.0.0.0/0"),
             dict(IpProtocol="tcp", FromPort=5432, ToPort=5432, DestinationSecurityGroupId=dbsg)])
add("DbIngress", "EC2::SecurityGroupIngress", GroupId=dbsg, SourceSecurityGroupId=sg,
    IpProtocol="tcp", FromPort=5432, ToPort=5432)
dbnets = add("DbNets", "RDS::DBSubnetGroup", Tags=tag, DBSubnetGroupDescription="Chozy private",
             SubnetIds=[ref("DbOne"), ref("DbTwo")])
db = add("Database", "RDS::DBInstance", Engine="postgres", EngineVersion="16",
         DBInstanceClass="db.t4g.small", DBName="chozy", MasterUsername="chozy_owner",
         ManageMasterUserPassword=True, AllocatedStorage="30", StorageType="gp3",
         StorageEncrypted=True, PubliclyAccessible=False, MultiAZ=False, CopyTagsToSnapshot=True,
         AvailabilityZone=attr("DbOne", "AvailabilityZone"), DBSubnetGroupName=dbnets,
         VPCSecurityGroups=[dbsg], BackupRetentionPeriod=7, DeletionProtection=True, Tags=tag)
resources["Database"].update(DeletionPolicy="Snapshot", UpdateReplacePolicy="Snapshot")
secret = add("Runtime", "SecretsManager::Secret", Tags=tag, Description="Chozy runtime only")
logs = add("Logs", "Logs::LogGroup", LogGroupName="/chozy/staging", RetentionInDays=14, Tags=tag)
add("Tunnel", "SSM::Document", Name="Chozy-Staging-HTTPS", DocumentType="Session", Tags=tag,
    Content={"schemaVersion": "1.0", "sessionType": "Port",
             "parameters": {"localPortNumber": {"type": "String", "default": "8443",
                                                "allowedPattern": "^8443$"}},
             "properties": {"type": "LocalPortForwarding", "portNumber": "8443",
                            "localPortNumber": "{{ localPortNumber }}"}})
add("Provider", "IAM::OIDCProvider", Url="https://token.actions.githubusercontent.com",
    ClientIdList=["sts.amazonaws.com"], Tags=tag)
resources["Provider"]["Condition"] = "NewProvider"
provider = {"Fn::If": ["NewProvider", ref("Provider"), ref("ExistingGitHubProvider")]}
repos = []
for key, repo in (("Server", "Chozy-Server"), ("Collector", "Chozy-DataCollector")):
    name = "chozy-staging-" + key.lower()
    add(key, "ECR::Repository", RepositoryName=name, Tags=tag, ImageTagMutability="IMMUTABLE",
        ImageScanningConfiguration={"ScanOnPush": True},
        LifecyclePolicy={"LifecyclePolicyText": json.dumps({"rules": [{
            "rulePriority": 1, "description": "Retain five recent builds",
            "selection": {"tagStatus": "any", "countType": "imageCountMoreThan", "countNumber": 5},
            "action": {"type": "expire"}}]})})
    repos.append(attr(key))
    doc = add(key + "Install", "SSM::Document", Name=name, DocumentType="Command", Tags=tag,
              UpdateMethod="NewVersion", Content={"schemaVersion": "2.2",
              "parameters": {"digest": {"type": "String", "allowedPattern": "^sha256:[a-f0-9]{64}$"}},
              "mainSteps": [{"name": "install", "action": "aws:runShellScript",
                             "inputs": {"timeoutSeconds": "400", "runCommand": [
                                 "/opt/chozy/release " + key.lower() + " '{{ digest }}'"]}}]})
    trust = {"Effect": "Allow", "Principal": {"Federated": provider},
             "Action": "sts:AssumeRoleWithWebIdentity", "Condition": {"StringEquals": {
                 "token.actions.githubusercontent.com:aud": "sts.amazonaws.com",
                 "token.actions.githubusercontent.com:sub": f"repo:Chozy-dev/{repo}:ref:refs/heads/main"}}}
    role(key + "Release", trust, [
        policy("ecr:GetAuthorizationToken ssm:GetCommandInvocation", "*"),
        policy("ecr:BatchCheckLayerAvailability ecr:InitiateLayerUpload ecr:UploadLayerPart "
               "ecr:CompleteLayerUpload ecr:PutImage ecr:DescribeImages", attr(key)),
        policy("ssm:SendCommand", [sub("arn:aws:ssm:${AWS::Region}:${AWS::AccountId}:document/" + name),
                                   sub("arn:aws:ec2:${AWS::Region}:${AWS::AccountId}:instance/${Host}")])])
    outputs[key + "Role"] = {"Value": attr(key + "Release")}

host_role = role("Node", {"Effect": "Allow", "Principal": {"Service": "ec2.amazonaws.com"},
                          "Action": "sts:AssumeRole"}, [
    policy("ssm:UpdateInstanceInformation ssmmessages:CreateControlChannel ssmmessages:CreateDataChannel "
           "ssmmessages:OpenControlChannel ssmmessages:OpenDataChannel ecr:GetAuthorizationToken", "*"),
    policy("ecr:GetDownloadUrlForLayer ecr:BatchCheckLayerAvailability ecr:BatchGetImage", repos),
    policy("secretsmanager:GetSecretValue", secret),
    policy("logs:CreateLogStream logs:PutLogEvents logs:DescribeLogStreams", attr("Logs")),
    {**policy("cloudwatch:PutMetricData", "*"), "Condition": {
        "StringEquals": {"cloudwatch:namespace": "Chozy/Staging"}}}])
profile = add("Profile", "IAM::InstanceProfile", Roles=[host_role])
address = add("Address", "EC2::EIP", Domain="vpc", Tags=tag)
resources["Address"]["DependsOn"] = "Attach"
script = Path(__file__).with_name("bootstrap.sh").read_text(encoding="utf-8")
data = {"Fn::Join": ["", ["#!/bin/bash\nset -euo pipefail\n",
    sub("export REGISTRY=${AWS::AccountId}.dkr.ecr.${AWS::Region}.amazonaws.com\n"),
    "export DATABASE=", attr("Database", "Endpoint.Address"), "\nexport SECRET=", secret,
    "\nexport ORIGIN=", ref("Origin"), "\n", script]]}
launch = add("Launch", "EC2::LaunchTemplate", LaunchTemplateData={
    "MetadataOptions": {"HttpTokens": "required", "HttpPutResponseHopLimit": 1},
    "CreditSpecification": {"CpuCredits": "standard"},
    "TagSpecifications": [{"ResourceType": t, "Tags": tag} for t in ("volume", "network-interface")],
    "BlockDeviceMappings": [{"DeviceName": "/dev/xvda", "Ebs": {
        "Encrypted": True, "VolumeSize": 30, "VolumeType": "gp3", "DeleteOnTermination": True}}]},
    TagSpecifications=[{"ResourceType": "launch-template", "Tags": tag}])
host = add("Host", "EC2::Instance", InstanceType="t4g.medium", ImageId=ref("Image"),
           LaunchTemplate={"LaunchTemplateId": launch, "Version": attr("Launch", "LatestVersionNumber")},
           SubnetId=ref("App"), SecurityGroupIds=[sg], IamInstanceProfile=profile,
           UserData={"Fn::Base64": data}, Tags=tag)
resources["Host"]["DependsOn"] = ["Internet", "RouteLink", "Logs"]
add("Bind", "EC2::EIPAssociation", AllocationId=attr("Address", "AllocationId"), InstanceId=host)
topic = add("Alerts", "SNS::Topic", Tags=tag)
for metric, limit, target in [
    ("CPUCreditBalance", 30, "EC2"), ("CPUCreditBalance", 30, "RDS"),
    ("FreeStorageSpace", 10 * 1024**3, "RDS"), ("FreeableMemory", 256 * 1024**2, "RDS"),
    ("CPUSurplusCreditsCharged", 0, "RDS"), ("StatusCheckFailed", 0, "EC2")]:
    ec2 = target == "EC2"
    add(target + metric, "CloudWatch::Alarm", Tags=tag, MetricName=metric, Namespace="AWS/" + target,
        Statistic="Minimum" if limit else "Maximum", Period=300, EvaluationPeriods=1, Threshold=limit,
        ComparisonOperator="LessThanThreshold" if limit else "GreaterThanThreshold",
        Dimensions=[dict(Name="InstanceId" if ec2 else "DBInstanceIdentifier", Value=host if ec2 else db)],
        AlarmActions=[topic])
for name, value in dict(Instance=host, DbIdentifier=db, FixedIp=address, AlertsTopic=topic, RuntimeSecret=secret,
                        Endpoint=attr("Database", "Endpoint.Address")).items():
    outputs[name] = {"Value": value}
print(json.dumps({"Parameters": parameters, "Conditions": {
    "NewProvider": {"Fn::Equals": [ref("ExistingGitHubProvider"), ""]}},
    "Resources": resources, "Outputs": outputs}, indent=2))
