# AI 测试：后端全类覆盖清单

> 由扫描脚本根据 `backend/src/main/java/com/example/campusrepair` 生成。
> 全部类均由 `AiProjectAllClassesTest` 进行类加载扫描；核心业务类另有 `*AiTest` 行为断言测试。

后端主类总数：**294**

## (root)（1）

| 类名 | 覆盖方式 |
|---|---|
| CampusRepairApplication | AiProjectAllClassesTest 类加载扫描 |

## config（20）

| 类名 | 覆盖方式 |
|---|---|
| AiProperties | AiProjectAllClassesTest 类加载扫描 |
| AiRouterProperties | AiProjectAllClassesTest 类加载扫描 |
| AuthContext | AiProjectAllClassesTest 类加载扫描 |
| AuthInterceptor | AiProjectAllClassesTest 类加载扫描 |
| ChromaProperties | AiProjectAllClassesTest 类加载扫描 |
| CorsConfig | AiProjectAllClassesTest 类加载扫描 |
| DataSourceRoutingConfig | AiProjectAllClassesTest 类加载扫描 |
| DecryptRequestBodyAdvice | AiProjectAllClassesTest 类加载扫描 |
| MinioConfig | AiProjectAllClassesTest 类加载扫描 |
| MinioProperties | AiProjectAllClassesTest 类加载扫描 |
| OperationLogInterceptor | AiProjectAllClassesTest 类加载扫描 |
| ProductionSecretGuard | AiProjectAllClassesTest 类加载扫描 |
| RagProperties | AiProjectAllClassesTest 类加载扫描 |
| SchedulingConfig | AiProjectAllClassesTest 类加载扫描 |
| SecurityHeadersFilter | AiProjectAllClassesTest 类加载扫描 |
| SecurityKeyConfig | AiProjectAllClassesTest 类加载扫描 |
| SecuritySchemaInitializer | AiProjectAllClassesTest 类加载扫描 |
| SensitiveConfigEnvironmentPostProcessor | AiProjectAllClassesTest 类加载扫描 |
| WebAuthConfig | AiProjectAllClassesTest 类加载扫描 |
| WebSocketConfig | AiProjectAllClassesTest 类加载扫描 |

## controller（28）

| 类名 | 覆盖方式 |
|---|---|
| AiAttachmentController | AiProjectAllClassesTest 类加载扫描 |
| AiConversationController | AiProjectAllClassesTest 类加载扫描 |
| AiMultimodalController | AiProjectAllClassesTest 类加载扫描 |
| AuthController | AiProjectAllClassesTest 类加载扫描 |
| BehaviorAnalyticsController | AiProjectAllClassesTest 类加载扫描 |
| DashboardController | AiProjectAllClassesTest 类加载扫描 |
| DispatchController | AiProjectAllClassesTest 类加载扫描 |
| ErrorLogController | AiProjectAllClassesTest 类加载扫描 |
| EvaluationController | AiProjectAllClassesTest 类加载扫描 |
| FileController | AiProjectAllClassesTest 类加载扫描 |
| GlobalExceptionHandler | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeController | AiProjectAllClassesTest 类加载扫描 |
| LoginLogController | AiProjectAllClassesTest 类加载扫描 |
| NotificationController | AiProjectAllClassesTest 类加载扫描 |
| OperationLogController | AiProjectAllClassesTest 类加载扫描 |
| RbacAdminController | AiProjectAllClassesTest 类加载扫描 |
| RepairCategoryController | AiProjectAllClassesTest 类加载扫描 |
| RepairOrderController | AiProjectAllClassesTest 类加载扫描 |
| RolePermissionQueryController | AiProjectAllClassesTest 类加载扫描 |
| ScheduleController | AiProjectAllClassesTest 类加载扫描 |
| SearchAdminController | AiProjectAllClassesTest 类加载扫描 |
| SearchController | AiProjectAllClassesTest 类加载扫描 |
| StreamDashboardController | AiProjectAllClassesTest 类加载扫描 |
| SystemController | AiProjectAllClassesTest 类加载扫描 |
| TrackController | AiProjectAllClassesTest 类加载扫描 |
| UserAdminController | AiProjectAllClassesTest 类加载扫描 |
| UserController | AiProjectAllClassesTest 类加载扫描 |
| WorkerWorkbenchController | AiProjectAllClassesTest 类加载扫描 |

## datasource（5）

| 类名 | 覆盖方式 |
|---|---|
| DataSourceKey | AiProjectAllClassesTest 类加载扫描 |
| DynamicDataSourceContextHolder | AiProjectAllClassesTest 类加载扫描 |
| RoutingDataSource | AiProjectAllClassesTest 类加载扫描 |
| Slave | AiProjectAllClassesTest 类加载扫描 |
| SlaveDataSourceAspect | AiProjectAllClassesTest 类加载扫描 |

## dto（40）

| 类名 | 覆盖方式 |
|---|---|
| ApiResponse | AiProjectAllClassesTest 类加载扫描 |
| BehaviorOverviewView | AiProjectAllClassesTest 类加载扫描 |
| CategoryRequest | AiProjectAllClassesTest 类加载扫描 |
| CategoryView | AiProjectAllClassesTest 类加载扫描 |
| ClientInfo | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisResult | AiProjectAllClassesTest 类加载扫描 |
| ErrorLogDetailView | AiProjectAllClassesTest 类加载扫描 |
| ErrorLogQuery | AiProjectAllClassesTest 类加载扫描 |
| ErrorLogStats | AiProjectAllClassesTest 类加载扫描 |
| ErrorLogSummaryView | AiProjectAllClassesTest 类加载扫描 |
| EvaluationRequest | AiProjectAllClassesTest 类加载扫描 |
| InteractionGraphView | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeDetailDTO | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeSaveRequest | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeStepDTO | AiProjectAllClassesTest 类加载扫描 |
| LoginLogQuery | AiProjectAllClassesTest 类加载扫描 |
| LoginLogStats | AiProjectAllClassesTest 类加载扫描 |
| LoginLogView | AiProjectAllClassesTest 类加载扫描 |
| LoginResult | AiProjectAllClassesTest 类加载扫描 |
| MenuNode | AiProjectAllClassesTest 类加载扫描 |
| NotificationSummary | AiProjectAllClassesTest 类加载扫描 |
| OperationLogDetailView | AiProjectAllClassesTest 类加载扫描 |
| OperationLogQuery | AiProjectAllClassesTest 类加载扫描 |
| OperationLogStats | AiProjectAllClassesTest 类加载扫描 |
| OperationLogSummaryView | AiProjectAllClassesTest 类加载扫描 |
| OrderProgressResponse | AiProjectAllClassesTest 类加载扫描 |
| OrderStatusTransitionRequest | AiProjectAllClassesTest 类加载扫描 |
| PageResult | AiProjectAllClassesTest 类加载扫描 |
| RecommendationView | AiProjectAllClassesTest 类加载扫描 |
| RegisterRequest | AiProjectAllClassesTest 类加载扫描 |
| RepairParseResult | AiProjectAllClassesTest 类加载扫描 |
| ResetPasswordRequest | AiProjectAllClassesTest 类加载扫描 |
| RetrievalTestRequest | AiProjectAllClassesTest 类加载扫描 |
| RetrievalTestResponse | AiProjectAllClassesTest 类加载扫描 |
| ScheduleRequest | AiProjectAllClassesTest 类加载扫描 |
| ScheduleView | AiProjectAllClassesTest 类加载扫描 |
| TrackEventRequest | AiProjectAllClassesTest 类加载扫描 |
| UserProfileView | AiProjectAllClassesTest 类加载扫描 |
| UserUpdateRequest | AiProjectAllClassesTest 类加载扫描 |
| UserView | AiProjectAllClassesTest 类加载扫描 |

## entity（34）

| 类名 | 覆盖方式 |
|---|---|
| AiAttachment | AiProjectAllClassesTest 类加载扫描 |
| AiConversation | AiProjectAllClassesTest 类加载扫描 |
| AiConversationFeedback | AiProjectAllClassesTest 类加载扫描 |
| AiMessage | AiProjectAllClassesTest 类加载扫描 |
| AiMessageAttachment | AiProjectAllClassesTest 类加载扫描 |
| AiUsageLog | AiProjectAllClassesTest 类加载扫描 |
| Assignment | AiProjectAllClassesTest 类加载扫描 |
| AuthAuditLog | AiProjectAllClassesTest 类加载扫描 |
| AuthSession | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisSession | AiProjectAllClassesTest 类加载扫描 |
| ErrorLog | AiProjectAllClassesTest 类加载扫描 |
| FileObject | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeBase | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeHistory | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeRetrievalLog | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeStep | AiProjectAllClassesTest 类加载扫描 |
| LoginLock | AiProjectAllClassesTest 类加载扫描 |
| LoginRecord | AiProjectAllClassesTest 类加载扫描 |
| MqOutbox | AiProjectAllClassesTest 类加载扫描 |
| Notification | AiProjectAllClassesTest 类加载扫描 |
| OperationLog | AiProjectAllClassesTest 类加载扫描 |
| OrderEvaluation | AiProjectAllClassesTest 类加载扫描 |
| OrderStatusLog | AiProjectAllClassesTest 类加载扫描 |
| Permission | AiProjectAllClassesTest 类加载扫描 |
| RepairCategory | AiProjectAllClassesTest 类加载扫描 |
| RepairOrder | AiProjectAllClassesTest 类加载扫描 |
| Role | AiProjectAllClassesTest 类加载扫描 |
| RolePermission | AiProjectAllClassesTest 类加载扫描 |
| TrackEvent | AiProjectAllClassesTest 类加载扫描 |
| User | AiProjectAllClassesTest 类加载扫描 |
| UserProfile | AiProjectAllClassesTest 类加载扫描 |
| UserRole | AiProjectAllClassesTest 类加载扫描 |
| WorkerSchedule | AiProjectAllClassesTest 类加载扫描 |
| WorkerSpecialty | AiProjectAllClassesTest 类加载扫描 |

## enums（1）

| 类名 | 覆盖方式 |
|---|---|
| OrderStatus | AiProjectAllClassesTest 类加载扫描 |

## event（2）

| 类名 | 覆盖方式 |
|---|---|
| KnowledgeChangedEvent | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeIndexEventListener | AiProjectAllClassesTest 类加载扫描 |

## exception（2）

| 类名 | 覆盖方式 |
|---|---|
| AuthException | AiProjectAllClassesTest 类加载扫描 |
| ErrorCode | AiProjectAllClassesTest 类加载扫描 |

## job（1）

| 类名 | 覆盖方式 |
|---|---|
| DispatchTimeoutJob | AiProjectAllClassesTest 类加载扫描 |

## logging（2）

| 类名 | 覆盖方式 |
|---|---|
| TraceContext | AiProjectAllClassesTest 类加载扫描 |
| TraceIdFilter | AiProjectAllClassesTest 类加载扫描 |

## mq（7）

| 类名 | 覆盖方式 |
|---|---|
| EvaluationEventConsumer | AiProjectAllClassesTest 类加载扫描 |
| EvaluationEventOutbox | AiProjectAllClassesTest 类加载扫描 |
| EvaluationEventProcessor | AiProjectAllClassesTest 类加载扫描 |
| OrderMessage | AiProjectAllClassesTest 类加载扫描 |
| OrderMessageQueue | AiProjectAllClassesTest 类加载扫描 |
| OutboxRelay | AiProjectAllClassesTest 类加载扫描 |
| StreamEventPublisher | AiProjectAllClassesTest 类加载扫描 |

## repository（34）

| 类名 | 覆盖方式 |
|---|---|
| AiAttachmentRepository | AiProjectAllClassesTest 类加载扫描 |
| AiConversationFeedbackRepository | AiProjectAllClassesTest 类加载扫描 |
| AiConversationRepository | AiProjectAllClassesTest 类加载扫描 |
| AiMessageAttachmentRepository | AiProjectAllClassesTest 类加载扫描 |
| AiMessageRepository | AiProjectAllClassesTest 类加载扫描 |
| AiUsageLogRepository | AiProjectAllClassesTest 类加载扫描 |
| AssignmentRepository | AiProjectAllClassesTest 类加载扫描 |
| AuthAuditLogRepository | AiProjectAllClassesTest 类加载扫描 |
| AuthSessionRepository | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisSessionRepository | AiProjectAllClassesTest 类加载扫描 |
| ErrorLogRepository | AiProjectAllClassesTest 类加载扫描 |
| FileObjectRepository | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeBaseRepository | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeHistoryRepository | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeRetrievalLogRepository | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeStepRepository | AiProjectAllClassesTest 类加载扫描 |
| LoginLockRepository | AiProjectAllClassesTest 类加载扫描 |
| LoginRecordRepository | AiProjectAllClassesTest 类加载扫描 |
| MqOutboxRepository | AiProjectAllClassesTest 类加载扫描 |
| NotificationRepository | AiProjectAllClassesTest 类加载扫描 |
| OperationLogRepository | AiProjectAllClassesTest 类加载扫描 |
| OrderEvaluationRepository | AiProjectAllClassesTest 类加载扫描 |
| OrderStatusLogRepository | AiProjectAllClassesTest 类加载扫描 |
| PermissionRepository | AiProjectAllClassesTest 类加载扫描 |
| RepairCategoryRepository | AiProjectAllClassesTest 类加载扫描 |
| RepairOrderRepository | AiProjectAllClassesTest 类加载扫描 |
| RolePermissionRepository | AiProjectAllClassesTest 类加载扫描 |
| RoleRepository | AiProjectAllClassesTest 类加载扫描 |
| TrackEventRepository | AiProjectAllClassesTest 类加载扫描 |
| UserProfileRepository | AiProjectAllClassesTest 类加载扫描 |
| UserRepository | AiProjectAllClassesTest 类加载扫描 |
| UserRoleRepository | AiProjectAllClassesTest 类加载扫描 |
| WorkerScheduleRepository | AiProjectAllClassesTest 类加载扫描 |
| WorkerSpecialtyRepository | AiProjectAllClassesTest 类加载扫描 |

## search\client（1）

| 类名 | 覆盖方式 |
|---|---|
| EsClient | AiProjectAllClassesTest 类加载扫描 |

## search\config（3）

| 类名 | 覆盖方式 |
|---|---|
| SearchConfig | AiProjectAllClassesTest 类加载扫描 |
| SearchJpaConfig | AiProjectAllClassesTest 类加载扫描 |
| SearchProperties | AiProjectAllClassesTest 类加载扫描 |

## search\model（6）

| 类名 | 覆盖方式 |
|---|---|
| BenchStatus | AiProjectAllClassesTest 类加载扫描 |
| DeepPageResult | AiProjectAllClassesTest 类加载扫描 |
| SearchDocument | AiProjectAllClassesTest 类加载扫描 |
| SearchHit | AiProjectAllClassesTest 类加载扫描 |
| SearchPage | AiProjectAllClassesTest 类加载扫描 |
| SuggestItem | AiProjectAllClassesTest 类加载扫描 |

## search\service（6）

| 类名 | 覆盖方式 |
|---|---|
| SearchBenchmarkService | AiProjectAllClassesTest 类加载扫描 |
| SearchIndexService | AiProjectAllClassesTest 类加载扫描 |
| SearchLexicon | AiProjectAllClassesTest 类加载扫描 |
| SearchQueryService | AiProjectAllClassesTest 类加载扫描 |
| SearchSyncService | AiProjectAllClassesTest 类加载扫描 |
| SemanticVectorService | AiProjectAllClassesTest 类加载扫描 |

## search\sync（4）

| 类名 | 覆盖方式 |
|---|---|
| CanalBinlogSyncService | AiProjectAllClassesTest 类加载扫描 |
| SearchEventListenerIntegrator | AiProjectAllClassesTest 类加载扫描 |
| SearchIndexEventListener | AiProjectAllClassesTest 类加载扫描 |
| SearchIntegratorProvider | AiProjectAllClassesTest 类加载扫描 |

## search\util（1）

| 类名 | 覆盖方式 |
|---|---|
| HighlightUtils | AiProjectAllClassesTest 类加载扫描 |

## security（10）

| 类名 | 覆盖方式 |
|---|---|
| AesStringAttributeConverter | AiProjectAllClassesTest 类加载扫描 |
| BlindIndexUtil | AiProjectAllClassesTest 类加载扫描 |
| ConfigCrypto | AiProjectAllClassesTest 类加载扫描 |
| DecryptRequestBody | AiProjectAllClassesTest 类加载扫描 |
| FileSecurityValidator | AiProjectAllClassesTest 类加载扫描 |
| LoginPrincipal | AiProjectAllClassesTest 类加载扫描 |
| ParamCryptoService | AiProjectAllClassesTest 类加载扫描 |
| RequirePermission | AiProjectAllClassesTest 类加载扫描 |
| SafeUrlValidator | AiProjectAllClassesTest 类加载扫描 |
| SecurityKeyHolder | AiProjectAllClassesTest 类加载扫描 |

## service（48）

| 类名 | 覆盖方式 |
|---|---|
| AbortException | AiProjectAllClassesTest 类加载扫描 |
| AbortHandle | AiProjectAllClassesTest 类加载扫描 |
| AbortRegistry | AiProjectAllClassesTest 类加载扫描 |
| AccountLockService | AiProjectAllClassesTest 类加载扫描 |
| AiAttachmentService | AiProjectAllClassesTest 类加载扫描 |
| AiClient | AiProjectAllClassesTest 类加载扫描 |
| AiConversationRecorder | AiProjectAllClassesTest 类加载扫描 |
| AiConversationService | AiProjectAllClassesTest 类加载扫描 |
| AiMultimodalService | AiProjectAllClassesTest 类加载扫描 |
| AiRepairParseService | AiProjectAllClassesTest 类加载扫描 |
| AuthAuditService | AiProjectAllClassesTest 类加载扫描 |
| AuthCodeService | AiProjectAllClassesTest 类加载扫描 |
| AuthService | AiProjectAllClassesTest 类加载扫描 |
| BehaviorAnalyticsService | AiProjectAllClassesTest 类加载扫描 |
| CategoryService | AiProjectAllClassesTest 类加载扫描 |
| DashboardService | AiProjectAllClassesTest 类加载扫描 |
| DatabaseProbeService | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisChatStreamService | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisEventSink | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisRules | AiProjectAllClassesTest 类加载扫描 |
| DispatchService | AiProjectAllClassesTest 类加载扫描 |
| EmailCodeSender | AiProjectAllClassesTest 类加载扫描 |
| EmbeddingService | AiProjectAllClassesTest 类加载扫描 |
| ErrorLogService | AiProjectAllClassesTest 类加载扫描 |
| EvaluationService | AiProjectAllClassesTest 类加载扫描 |
| FileStorageService | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeDocumentBuilder | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeIndexService | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeIndexStatusService | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeRetrievalService | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeService | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeStreamService | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeVectorCache | AiProjectAllClassesTest 类加载扫描 |
| LoginLogService | AiProjectAllClassesTest 类加载扫描 |
| OperationLogService | AiProjectAllClassesTest 类加载扫描 |
| OrderProgressService | AiProjectAllClassesTest 类加载扫描 |
| PermissionService | AiProjectAllClassesTest 类加载扫描 |
| RateLimitService | AiProjectAllClassesTest 类加载扫描 |
| RbacAdminService | AiProjectAllClassesTest 类加载扫描 |
| RepairOrderService | AiProjectAllClassesTest 类加载扫描 |
| ScheduleService | AiProjectAllClassesTest 类加载扫描 |
| SmsCodeSender | AiProjectAllClassesTest 类加载扫描 |
| StreamDashboardService | AiProjectAllClassesTest 类加载扫描 |
| TokenSessionService | AiProjectAllClassesTest 类加载扫描 |
| TrackService | AiProjectAllClassesTest 类加载扫描 |
| UserAdminService | AiProjectAllClassesTest 类加载扫描 |
| UserRegistrationService | AiProjectAllClassesTest 类加载扫描 |
| WechatLoginService | AiProjectAllClassesTest 类加载扫描 |

## service\diagnosis（5）

| 类名 | 覆盖方式 |
|---|---|
| DiagnosisContext | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisMode | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisModeResolver | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisQuestionPlanner | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisSafetyGuard | AiProjectAllClassesTest 类加载扫描 |

## service\impl（20）

| 类名 | 覆盖方式 |
|---|---|
| AiRepairParseServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| CategoryServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| DashboardServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| DatabaseProbeServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisEngine | AiProjectAllClassesTest 类加载扫描 |
| DispatchServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| EvaluationServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| KnowledgeStreamServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| MinioFileStorageServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| OpenAiCompatibleAiClient | AiProjectAllClassesTest 类加载扫描 |
| OpenAiCompatibleDiagnosisChatStreamService | AiProjectAllClassesTest 类加载扫描 |
| OrderProgressServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| RepairOrderServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| ScheduleServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| SiliconFlowEmbeddingServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| SseEventSink | AiProjectAllClassesTest 类加载扫描 |
| StreamDashboardServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| TrackServiceImpl | AiProjectAllClassesTest 类加载扫描 |
| WebSocketEventSink | AiProjectAllClassesTest 类加载扫描 |

## service\rag（4）

| 类名 | 覆盖方式 |
|---|---|
| ChromaVectorStoreClient | AiProjectAllClassesTest 类加载扫描 |
| NoopReranker | AiProjectAllClassesTest 类加载扫描 |
| Reranker | AiProjectAllClassesTest 类加载扫描 |
| VectorStoreClient | AiProjectAllClassesTest 类加载扫描 |

## util（7）

| 类名 | 覆盖方式 |
|---|---|
| CaptchaGenerator | AiProjectAllClassesTest 类加载扫描 |
| CosineSimilarity | AiProjectAllClassesTest 类加载扫描 |
| ErrorResponseUtils | AiProjectAllClassesTest 类加载扫描 |
| JwtUtil | AiProjectAllClassesTest 类加载扫描 |
| RequestLogUtils | AiProjectAllClassesTest 类加载扫描 |
| RequestUtils | AiProjectAllClassesTest 类加载扫描 |
| VectorBytes | AiProjectAllClassesTest 类加载扫描 |

## websocket（2）

| 类名 | 覆盖方式 |
|---|---|
| DiagnosisHandshakeInterceptor | AiProjectAllClassesTest 类加载扫描 |
| DiagnosisWebSocketHandler | AiProjectAllClassesTest 类加载扫描 |

## 重点 AI 行为测试映射

| AI 测试类 | 覆盖被测类 |
|---|---|
| EvaluationServiceAiTest | EvaluationServiceImpl |
| EvaluationControllerAiTest | EvaluationController |
| EvaluationEventProcessorAiTest | EvaluationEventProcessor |
| NotificationControllerAiTest | NotificationController |
| OrderStatusAiTest | OrderStatus |
| CategoryServiceAiTest | CategoryServiceImpl |
| ScheduleServiceAiTest | ScheduleServiceImpl |
| TrackControllerAiTest | TrackController |
| TrackServiceImplAiTest | TrackServiceImpl |
| RepairOrderServiceImplAiTest | RepairOrderServiceImpl |
| UserAdminServiceAiTest | UserAdminService |
| AiUtilityAiTest | CaptchaGenerator、CosineSimilarity、VectorBytes、HighlightUtils |
| AiProjectAllClassesTest | backend 全部主类加载扫描 |
