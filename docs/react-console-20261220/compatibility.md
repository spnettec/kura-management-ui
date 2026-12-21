# Web2 功能对照

[操作手册](README.md) · [部署与回退](deployment.md) · [验证与限制](verification.md)

2026-12-21 ／ `+react10.pure` 默认发行、`+react10.dual` 双入口兼容。核对依据为 `org.eclipse.kura.web2` 中 `Console.java` 的 3 个静态资源和 37 个 Servlet 注册。计数按旧注册点，每个注册点可对应多个页面和动作。

**纯 React 版可以独立完成表内业务操作。** 上版的 10 项部分迁移和 3 项旧版专用功能已有新版路径。30 项标为「本机」，可从 React 或新版文件接口操作。5 项标为「共享」，由两个入口共用业务服务，或按入口决定重定向。另有 5 项「兼容入口」，用于原 GWT 的页面、资源与直接访问保护。仍需原 GWT RPC 客户端、自定义 GWT CSS/HTML 或原页面的站点，请保留双入口包。纯 React 版支持跳转旧书签，未复刻 GWT 协议。

功能可用范围取决于已安装的服务、账号与网关授权。页面覆盖与外场验证分别记录。详见[本机运维与选装功能](operations.md)、[实例管理和旧文件迁移](migration.md)、[SSL、日志和脚本校验](services.md)及[验证记录](verification.md)。

## 入口、登录和会话

| 注册名或资源 | 原地址 | 状态 | 现行路径与核对方式 |
| --- | --- | --- | --- |
| `www` | `/admin/*` | 兼容入口 | GWT 编译资源、序列化策略原样保留。React 单独挂在 `/console/`，检查离线加载和停用。 |
| `www/auth.html` | `/admin/auth` | 兼容入口 | 双入口能独立登录。纯 React 重定向至新版。 |
| `www/denali.html` | `/admin/console` | 兼容入口 | 双入口保留旧书签和登录跳转。纯 React 重定向至新版。 |
| `gwtLoginInfoService` | `/admin/login/loginInfo` | 本机 | `session/v1/authenticationInfo` 提供登录方式、端口和提示。实机核对。 |
| `redirectServlet` | `/` | 共享 | Web2 在场时只有原处理器决定默认首页。无 Web2 才启用 React 的精确路径跳转。测过三种模式与显式 Web2 设置。 |
| `notFoundAuthResourceServlet` | `/admin/auth.html` | 兼容入口 | 原页面直读保护返回 404。新版不提供对应映射。 |
| `notFoundConsoleResourceServlet` | `/admin/denali.html` | 兼容入口 | 原页面直读保护返回 404。新版不提供对应映射。 |
| `gwtPasswordAuthenticationService` | `/admin/login/password` | 本机 | `session/v1/login/password`。实测登录、强制改密、受限用户和注销。 |
| `sslAuthenticationServlet` | `/admin/login/cert` | 本机 | `session/v1/login/certificate`。纯 React 隔离副本已测端口跳转、TLS 1.3 双向握手、身份匹配、受限账号登录和注销，未替换保留机的证书。 |
| `denaliSessionService` | `/admin/denali/session` | 本机 | 当前身份、超时和注销。原 GWT 会话服务保留。 |
| `loginSessionService` | `/admin/login/session` | 本机 | `session/v1/currentIdentity`、`changePassword` 和 `logout`。本机注销后复查中心会话。 |
| `xsrfLoginServlet` | `/admin/login/xsrf` | 本机 | 登录后读取 `session/v1/xsrfToken`。口令更新后重新取得令牌。 |
| `xsrfDenaliServlet` | `/admin/denali/xsrf` | 本机 | 受保护请求带 XSRF 头。缺失令牌的实测请求被拒绝。过期时不重发原操作。 |

## 设备、通信和配置

下表中本机 REST 路径均相对同源 `/services/`。中心从 HTTPS API 进入原有任务通道，浏览器不会把中心凭据带到网关。

| 注册名 | 原地址 | 状态 | 现行路径与边界 |
| --- | --- | --- | --- |
| `statusService` | `/admin/denali/status` | 本机 | 概览与「设备诊断」读取 `local/v1/diagnostics/status`，含资源、进程运行时间、网卡、看门狗及定位。云连接、网络和安全维护页按服务显示状态。Kura 停机时由独立 Agent 提供运维通道。 |
| `deviceService` | `/admin/denali/device` | 本机 | 「设备诊断」查看设备、系统属性、JVM、线程堆栈和系统包。OSGi 清单显示版本、状态、签名及受限启停。容器与镜像使用编排服务，支持启停和移除镜像。无服务时给出提示。 |
| `logService` | `/admin/denali/logservice` | 本机 | 「设备日志」使用 `local/v1/logs/sources`、`lines` 和 `position`。文件翻页、增量跟随、提供者事件、堆栈和详细字段、另开窗口及应用后跟随均可用。中心的独立 Agent 通道保留。 |
| `networkService` | `/admin/denali/network` | 本机 | `local/v1/interfaces` 提供 Wi-Fi、蜂窝、租约及支持的探测操作。按网关提供者选择 NetworkManager 和 IPv4 / IPv6 本机防火墙，或使用 Agent 网络和防火墙事务。直写与带回退期限的事务分开。物理网络未经改动。 |
| `componentService` | `/admin/denali/component` | 本机 | [服务列表与新建组件](service-guide.md)、配置目录、详情与条件修改、实例增删、脚本校验和回执。普通服务支持固定或自动生成的 PID，可复制完整标识。管理员无需预设每个实例的 PID。按语言从 OSGi Bundle 获取名称与说明。可用「服务引用」查看依赖目标与候选过滤器。隐藏工厂、敏感属性及需专用页面的服务沿用写入限制。 |
| `packageService` | `/admin/denali/package` | 本机 | 「部署包」使用 `deploy/v2` 上传、从 HTTPS 安装、查询 Eclipse Marketplace 描述、核对版本、安装和卸载。签名信息取自清单。隔离站点已测，无安装反馈外发。 |
| `remoteManagementService` | `/admin/denali/remoteManagement` | 共享 | `local/v1/remote` 共用身份目录与续期记录。检查桥接、中心连接与控制权限，生成 CSR、暂存证书、首次绑定、切换通道、核对续期回执和原操作。网关保留注册、换中心和注销的决定权。两入口已互读同一组申请。同源浏览器的申请编号沿用含 `/admin/denali/` 的存储键。React 读取本地存储时不会向这个地址发请求。 |
| `snapshotServiceImpl` | `/admin/denali/snapshot` | 本机 | 快照列表、历史组件、保存、核对版本后回滚。管理员可按 PID 选择文件中的配置并预览，导入不会自动删除缺席的实例。 |
| `cloudServices` | `/admin/denali/cloudservices` | 本机 | `cloudconnection/v1` 提供连接状态与连接开关。`local/v1/cloud` 处理工厂约束、端点、组件和发布订阅的创建、条件修改和删除。实测隔离 MQTT 认证、连接、断开和事件。 |

## 密钥和身份

| 注册名 | 原地址 | 状态 | 现行路径与边界 |
| --- | --- | --- | --- |
| `gwtKeystoreServiceImpl` | `/admin/denali/keystore` | 本机 | 「密钥库与证书 → 密钥库服务」通过 `local/v1/stores` 管理文件或 PKCS#11 服务，预览并确认 CRL、口令或 PIN 等变更。系统库和已绑定服务有限制。证书条目仍走 `keystores/v2`。 |
| `gwtSslManagerServiceImpl` | `/admin/denali/ssl` | 本机 | 「安全 → SSL 管理」使用 `local/v1/ssl/catalog`、`configuration` 和 `change`。可新建、修改及删除工厂实例，设置两个库、协议、套件、主机名和吊销策略，预览后按原编号确认。 |
| `gatewayKeyService` | `/admin/denali/gatewayKey` | 共享 | 密钥状态、备份、核验、恢复、记录通过共享 Java 服务与独立密钥服务交互。实机两入口指纹一致，未替换真实密钥。 |
| `gatewayKeyHandoffService` | `/admin/denali/gatewayKeyHandoff` | 共享 | 保留原交接记录、请求编号和互斥校验。已测协议和 GWT 兼容流程，未在保留机发起交接。 |
| `gatewayRecoveryService` | `/admin/denali/gatewayRecovery` | 共享 | 查询独立恢复入口和证书。独立恢复服务仍在 JVM 外运行。未对保留机进行灾难恢复。 |
| `certificateService` | `/admin/denali/certificate` | 本机 | 密钥库、别名、证书链、导入、密钥对与 CSR。实机检查可读状态，未更换生产证书或私钥。 |
| `securityService` | `/admin/denali/security` | 本机 | 「安全维护」通过 `local/v1/protection` 查看安全服务、威胁管理、调试状态与篡改传感器。按权限确认复位、重载安全策略与命令行指纹。保留机只读，隔离适配器验证操作。 |
| `usersService` | `/admin/denali/users` | 本机 | `identity/v2` 处理账号、权限、口令和登录方式。隔离验证受限测试账号的创建、改密、访问拒绝及删除。 |

## 文件、Wires 和事件

| 注册名 | 原地址 | 状态 | 现行路径与边界 |
| --- | --- | --- | --- |
| `fileServlet` | `/admin/denali/file/*` | 本机 | 部署包、配置快照及资产 CSV 分别进入对应工具，组件和工厂图标由 `local/v1/icons` 按 PID 或工厂读取。新版无需访问旧文件 Servlet。 |
| `deviceSnapshotsServlet` | `/admin/denali/device_snapshots` | 本机 | 历史快照可整份、单个或任意多选 PID 导出 XML / JSON。可选中可迁移组件。已在纯 React 上读取原 Web2 整机文件并筛选导入。受保护内容不随文件迁移。 |
| `channelServlet` | `/admin/denali/assetsUpDownload` | 本机 | “旧版 CSV”兼容驱动表头，支持合并、替换和空字符串选项。已核对 400 行与 30 行原文件、重复显示名及双向交换。仍保留带版本的新格式。 |
| `logServlet` | `/admin/denali/log` | 本机 | 「设备日志 → 下载日志 ZIP」使用 `local/v1/logs/download`。包括获准目录的可读文件、Kura 轮转归档和可用的 journal。缺项会提示。Kura 停机时从独立 Agent 读服务日志。 |
| `skinServlet` | `/admin/denali/skin/*` | 本机 | `/console/skin/theme.json` 按允许的字段读取标题、品牌色、导航色、标志与站点图标。旧 CSS、脚本和 HTML 仅适用于原页面。可按[站点样式说明](operations.md)迁移。 |
| `wireGraphService` | `/admin/denali/wires` | 本机 | 创建节点、放置已有实例、移出画布和删除未上图实例。支持端口、坐标、连线及布局操作。移出前核对移除的连线数。 |
| `wiresSnapshotServlet` | `/admin/denali/wiresSnapshot` | 本机 | “Wires 快照”包含画布、节点配置及引用的驱动，支持 Web2 XML / JSON。纯 React 从空场景恢复 250 个驱动、1,000 个资产和 750 条连线，重启比对通过。 |
| `driverAndAssetService` | `/admin/denali/assetservices` | 本机 | 驱动与资产增删、关联、详情、实时读数与版本化通道编辑。`local/v1/points` 提供工厂及驱动实例的通道定义，并按版本和通道核对写入。已测模拟驱动无确认、回环写入成功和读回。 |
| `wiresBlinkService` | `/admin/sse` | 本机 | `workspace/v1/activity` 推送连线活动。实测续期后仍有新事件和画面帧，退出后注销监听。 |
| `eventService` | `/admin/denali/event` | 本机 | 「系统事件」通过 `local/v1/events` 显示原 22 类事件主题、对象标识与时间，支持筛选、暂停和增量刷新。Wires 闪烁仍用独立 SSE。 |

## 清单复核

在本目录运行 `python3 -B check_inventory.py`，会对照 `Console.java` 中实际注册的名称、路径及重复次数。脚本同时汇总状态并检查归类是否完整。它无法判断真实设备能力。另需执行纯 React 运行验证，并复核操作语义、账号授权和硬件边界。
