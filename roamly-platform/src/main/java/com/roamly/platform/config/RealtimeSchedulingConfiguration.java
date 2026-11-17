package com.roamly.platform.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 启用只负责连接保活的实时任务；业务恢复任务仍由后续调度阶段实现。 */
@Configuration
@EnableScheduling
public class RealtimeSchedulingConfiguration {}
