package com.chozy.server.analysis.service;

import com.chozy.server.analysis.dto.ManualAnalysisInput;
import java.math.BigDecimal;

public interface TrackedMarket {
  BigDecimal price(String name, BigDecimal shipping);
  ManualAnalysisEngine.Result track(ManualAnalysisInput input);
}
