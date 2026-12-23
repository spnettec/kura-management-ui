# 共享本机管理服务

该 Bundle 由 `kura-management-ui` 软件包交付。它不需要 GWT、React 或 Agent 进程，也不接管中心的授权、任务或网关注册。Core 和独立的密钥恢复服务不依赖本 Bundle。

[部署和回退](../../docs/react-console-20261220/deployment.md) · [能力与兼容性](../../docs/react-console-20261220/compatibility.md) · [实测](../../docs/react-console-20261220/verification.md)

## 服务与入口

- `META-INF/MANIFEST.MF` 导出 `org.eclipse.kura.management.local` 与 `org.eclipse.kura.management.local.remote` 1.0.0。Web2 通过前一个包的普通 Java 接口调用 `GatewayKeyService` 和 `GatewayKeyHandoffService`，在自身的 RPC 适配层转换 GWT 数据模型。保留原操作编号、互斥和回执。不向浏览器传递本机特权通道。
- `OSGI-INF/*.xml` 注册 Declarative Services 组件及各自的服务引用。REST 资源通过 Kura 原有的 Jakarta REST Whiteboard 提供。各组件分别解析依赖。缺少 Wires 或部署服务时仍可登录和管理其他有权限的模块。
- `GET /services/local/v1/features` 根据当前会话、已注册的资源和服务条件生成可用功能。受保护的本机调用需要 HTTPS 或经 Core 明确授权的 HTTP 端口，并校验会话用户、角色及 XSRF 令牌。主密钥功能仅在 HTTPS 下可用。权限变化或服务注销后操作仍可能被拒绝。
- `/services/local/v1/keys` 与 Web2 调用相同的密钥工作流。本机密钥备份、密钥交接、独立恢复和证书库管理是不同的操作。保留独立恢复入口的证书和地址。出现不确定结果时查询原操作，禁止换编号重试。
- `/services/workspace/v1/` 提供 Wires 画布、驱动与资产、通道以及连线活动 SSE。网络事务与本机直接配置按提供者区分。主机维护、系统软件包升级、Agent 升级及 Kura 停机时的日志查看由独立管理通道提供。

## 本机运维与选装服务

除公开的主题入口外，下表新资源均相对 `/services/local/v1/`。管理员权限和各能力的角色判断由服务端执行。浏览器只接受与当前操作相符的回执。直写设备或调用外部服务可能无法回滚，遇到结果未知时请核实原操作和实际状态。

| 接口 | 约定 |
| --- | --- |
| `diagnostics/status`、`threads`、`containers`、`images` | 设备信息、JVM、线程、容器与镜像按需读取。Linux 系统内存单独从 `/proc/meminfo` 读。管理员通过 `diagnostics/workloads` 提交编排操作。 |
| `events`、`protection` | 事件保留 256 条，使用 generation 和 after 游标。维护权限可读安全状态及复位告警，指纹变更另需管理员。 |
| `remote` | 新旧入口共用本机身份申请、证书处理和续期记录。旧版 Java RPC 适配器依赖 `org.eclipse.kura.management.local.remote`，REST 使用同一套服务，状态与通道授权来自网关。单独移除 Web2 不影响已保存的申请。 |
| `points`、`configuration/targets`、`icons` | 按当前驱动或工厂请求通道定义。每次至多写 16 个点，逐点返回确认情况。按 PID 读取服务引用、可用目标及组件图标。 |
| `stores`、`cloud` | 密钥库服务配置与证书条目分开。文件库和允许的 PKCS#11 配置使用预览与确认。云连接修订覆盖整个连接栈，连接与断开继续调用业务 REST。 |
| `interfaces` | 可选网络服务提供状态、无线探测、租约与校验。原生网络写入通过 `/services/networkConfiguration/v1/`，无倒计时回退。Agent 事务保持独立。 |

站点主题通过页面同源的 `/console/skin/theme.json` 提供，无需登录。只读取约定的静态资源，详见[本机运维与选装功能](../../docs/react-console-20261220/operations.md)。

## SSL、日志和脚本校验

三个资源均使用本网关的 REST 会话和 XSRF 令牌。通过 `local/v1/features` 检查本次会话可用的入口。路径均相对 `/services/local/v1/`。网页不需要访问 `/admin/denali/`。

| 能力 | 接口与约定 |
| --- | --- |
| `ssl` | 管理员通过 `GET ssl/catalog` 列出 SSL 工厂、已注册的可配置服务、密钥库和 JVM 支持的选项。`GET ssl/configuration?pid=…` 返回修订和八项配置。`POST ssl/change` 的动作是 `create`、`update` 或 `delete`，使用下文的预览及操作回执流程。修改只写变化的字段，删除限工厂实例。 |
| `logs` | `kura.device` 或管理员可用 `GET logs/sources`。按 `pid`、`mode=file` 或 `mode=provider` 请求 `GET logs/lines`，`limit` 为 1 至 250，前端默认读取 200 条，后续用编码过的 `before` 或 `after` 二选一。最新记录在前。过期游标返回 409。`GET logs/position` 只给出提交前的运行日志边界。`GET logs/download` 返回 ZIP，检查 `X-Kura-Journal`、`X-System-Journal` 和 `X-Skipped-Logs`。文件路径由配置决定。 |
| `scripts` | 至少一个 `ScriptValidationService` 可用时注册。管理员读取 `GET scripts/languages`，按语言名向 `POST scripts/validate?language=…` 提交 UTF-8 原文，使用 `application/octet-stream`。上限 256 KiB。响应区分 `valid`、`invalid`、`warning`、`unavailable`。校验不更新配置。Camel 可加载路由定义，只检查可信内容。 |

参见[操作说明和验证范围](../../docs/react-console-20261220/services.md)。本机日志经现有日志提供者、已配置的目录和受限 journal 导出服务读取，不改动 Agent 的采集链路。

## 配置操作

组件目录来自 `/services/configuration/v2/configurableComponents`。`GET /services/local/v1/configuration` 返回当前组件修订和 `updateEnabled`。本机管理员可直接修改已注册普通服务的可写字段。界面手填的固定 PID 和自动生成的 PID 使用同一规则，实例标识只读。`POST /services/local/v1/configuration/update` 重新核实会话、`kura.admin`、实时服务目录、工厂、字段定义及修订。旧修订返回 409。保存后按原 PID 读回。

`kura.local.configuration.update.pids` 无需为普通服务配置。旧属性保留给服务目录以外已明确授权的配置和旧快照的单例导入。网络、账号、密钥和 Wires 等继续使用专用入口。此规则不改变中心经 Agent 发起的远程写入。

历史浏览、保存、回滚和文件交换由 `/services/local/v1/snapshot` 下的资源完成。历史值来自 Core 还原的逻辑快照，包含相应增量。历史预览不能直接写入。回滚前须核对最新快照编号。Core 为大规模回滚单独扩展了记录容量，其他批量写入的限制保持不变。导出的配置文件用于交换，不能代替含密钥和完整增量链的网关备份。

新 Core 可选提供 `org.eclipse.kura.core.configuration.snapshot.SnapshotQuery` 1.0.0。只有当它与当前 `ConfigurationService` 来自同一服务对象时，共享层才按版本读取 PID 目录或单个组件。旧版 Core 或服务缺失时，仍可使用原 `getSnapshot`。Core 会核对当前增量基准 XML 和相关增量文件摘要，仅复用匹配的版本，并复制返回值。早期版本或不匹配的文件仍经原解码路径。仅浏览使用此优化，整份导出和回滚不取局部视图。

在 UI 仓库根目录使用匹配的 Java 21、Maven 3 及 YOFC 公共依赖运行测试。

```sh
mvn -B -Dmaven.repo.local="$HOME/.m2/repository" -f bundles/org.eclipse.kura.management.local/pom.xml test
```

## 服务列表和元数据语言

- `GET /services/local/v1/components/services?locale=zh` 按网关本地管理员身份、配置服务和 OSGi 注册表返回普通服务、显示名与可删除标志。保留实例别名，排除隐藏服务、驱动、资产、流程节点和专用入口。只读取匹配服务的元数据。选择后通过原配置接口获取单个 PID。
- `GET /services/local/v1/components/catalog?locale=en&scope=services` 仅返回普通工厂和可见的实例。省略 `scope` 可获得完整目录。省略 `locale` 时保留旧目录响应。普通工厂实例仍由 `components/change` 预览和提交，后端再次检查工厂、目标和依赖。
- `BundleLabels` 使用 YOFC 原有的 `ComponentConfiguration.getLocalizedDefinition` 和 `ComponentUtil.getResourceBundle`。静态资产按需解析 Bundle 的资源，动态元数据保留提供者的语言视图。通道内 `+` 开头的公共属性用资产资源，驱动扩展属性用其所属驱动的资源。名称、描述和选项标签只影响显示，原始 AD 决定字段 ID、类型、约束与值。
- 两种语言为 `zh` 和 `en`。`workspace/v1/detail` 省略语言时保留原接口，导出和持久化不带显示翻译。分页缓存区分语言和修订。参见[操作图解](../../docs/react-console-20261220/service-guide.md)。
