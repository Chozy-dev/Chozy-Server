"""Read-only CloudWatch report for one recorded Chozy staging interval (UTC)."""
import argparse
import datetime as dt
import json
import math
import subprocess
from pathlib import Path


def aws(*args):
    return json.loads(subprocess.check_output(
        ["aws", "--region", "ap-northeast-2", "--output", "json", *args]))


def queries(host, db):
    result = []
    for service, name, measures in (
        ("AWS/EC2", [{"Name": "InstanceId", "Value": host}],
         "CPUUtilization CPUCreditBalance"),
        ("AWS/RDS", [{"Name": "DBInstanceIdentifier", "Value": db}],
         "CPUUtilization CPUCreditBalance CPUSurplusCreditBalance CPUSurplusCreditsCharged "
         "FreeableMemory FreeStorageSpace TransactionLogsGeneration DiskQueueDepth"),
        ("Chozy/Staging", [], "AvailableMemory"),
    ):
        for metric in measures.split():
            result.append(dict(Id="m" + str(len(result)), Label=service + "/" + metric,
                MetricStat=dict(Metric=dict(Namespace=service, MetricName=metric, Dimensions=name),
                                Period=300, Stat="Sum" if metric.endswith("Charged") else "Average")))
    return result


def summarize(rows):
    report = {}
    for row in rows:
        values = sorted(row["Values"])
        if not values or row["StatusCode"] != "Complete":
            report[row["Label"]] = {"incomplete": True}
            continue
        report[row["Label"]] = dict(samples=len(values), low=values[0], high=values[-1],
                                    mean=sum(values) / len(values))
    return report


def timings(path, start, end):
    values = []
    count = limited = client_errors = server_errors = 0
    with path.open(encoding="utf-8") as log:
        for line in log:
            stamp, status, elapsed = line.split()
            if not start <= dt.datetime.fromisoformat(stamp) < end:
                continue
            code = int(status)
            count += 1
            if 200 <= code < 300:
                values.append(float(elapsed) * 1000)
            elif 400 <= code < 500:
                client_errors += 1
                limited += code == 429
            elif code >= 500:
                server_errors += 1
    if not count:
        return {"incomplete": True}
    report = dict(count=count, http2xx=len(values), http4xx=client_errors, http429=limited,
                  http5xx=server_errors, non2xx_rate=(count - len(values)) / count)
    if not values:
        return dict(report, incomplete=True)
    values.sort()
    report["success"] = {
        f"p{p}_ms": values[math.ceil(len(values) * p / 100) - 1] for p in (50, 95, 99)}
    return report


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("start", type=dt.datetime.fromisoformat)
    cli.add_argument("end", type=dt.datetime.fromisoformat)
    cli.add_argument("timing_log", type=Path)
    args = cli.parse_args()
    if not (args.start.tzinfo and args.end.tzinfo and args.start < args.end):
        cli.error("Supply an ordered interval with UTC offsets")
    stack = aws("cloudformation", "describe-stacks", "--stack-name", "chozy-staging")["Stacks"][0]
    if {"Key": "Project", "Value": "Chozy"} not in stack["Tags"]:
        cli.error("Unexpected project")
    ids = {o["OutputKey"]: o["OutputValue"] for o in stack["Outputs"]}
    data = aws("cloudwatch", "get-metric-data", "--start-time", args.start.isoformat(),
               "--end-time", args.end.isoformat(), "--metric-data-queries",
               json.dumps(queries(ids["Instance"], ids["DbIdentifier"])))
    print(json.dumps({"metrics": summarize(data["MetricDataResults"]),
                      "api": timings(args.timing_log, args.start, args.end)}, indent=2))
