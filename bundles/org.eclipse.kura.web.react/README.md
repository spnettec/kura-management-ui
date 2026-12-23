# 本机 React 页面

`org.eclipse.kura.web.react` 是静态资源 Bundle。它在 `/console/` 提供本机入口，无须 Agent、中心、Node.js 或外部站点。业务 REST 由 Core、[本机管理服务](../org.eclipse.kura.management.local/README.md) 和已安装的业务模块提供。`/services/workspace/v1/` 的 Java 实现已随 Wires 读写、目录缓存和 SSE 迁入本机管理服务。

[操作手册](../../docs/react-console-20261220/README.md) · [部署和回退](../../docs/react-console-20261220/deployment.md) · [实机记录](../../docs/react-console-20261220/verification.md) · [Wires 基准](../../benchmarks/wires/README.md)

## 构建

在多仓库根目录使用 JDK 21、Maven 3、Python 3、`ar` 和已安装必要 API 的 Maven 缓存。工作空间 `kura/build-all.sh`、UI 根 POM 和开发运行集默认选择纯 React。仍有 GWT 客户端的现场使用 `KURA_UI_MODE=dual`。仅维护历史 Web2 时选择 `KURA_UI_MODE=web2`。

```sh
export KURA_MAVEN_REPO="$HOME/.m2/repository"
ui=kura-management-ui/bundles/org.eclipse.kura.web.react/build.sh
# 仅静态 Bundle
"$ui"
# 默认发行版，含本机管理服务和 React，跳过 GWT
WITH_REACT_DEB=1 "$ui"
# 双入口兼容版，另含 Web2
WITH_REACT_DEB=1 KURA_UI_MODE=dual "$ui"
```

三条命令按需选用。加 `-DreleaseBuild` 使用无快照时间戳的版本。构建 deb 时脚本核对包名、版本、Bundle 集合与前端资源。直接运行 UI 根 POM 也可构建，兼容版加 `-Pweb2-compat`。

可通过 `KURA_EMBEDDED_ZIP` 传入前端制品的绝对路径，同时提供已独立核对的 `KURA_EMBEDDED_SHA256`。这种方式打包时无需前端源码。未提供 ZIP 时使用 Node.js 24.15 从相邻的 `kura-management-console/frontend/react` 重新构建。可用 `KURA_CONSOLE_FRONTEND` 指定该目录。若缺少 Vite，脚本会运行 `npm ci`。Maven 参数 `-o` 只影响 Maven 的依赖解析。

`unpack.py` 核对整包摘要、清单、路径和各文件摘要。生成树位于 `target/classes/www`。生成 deb 时另核对即将打包的 JAR 摘要。输出位于 UI 仓库的 `distrib/target/deb/`。不同模式共享输出目录，请先归档上一份成品。

## 使用

- `/console/` 和主题文件使用网关已开启的 HTTP 或 HTTPS 监听。推荐通过 HTTPS 登录。HTTP 登录需要 Core 明确允许该端口、开启 REST 会话和密码认证，密码及管理请求会明文传输。站点未放行 HTTP 时仍可打开页面查看提示。
- 证书入口在密码登录按钮下方。普通 HTTPS 页面显示“前往证书登录端口”，进入受信的客户端证书端口后显示“使用客户端证书登录”。端口由快照和 REST 允许列表决定，详见[登录与端口配置](../../docs/react-console-20261220/deployment.md#登录与端口配置)。
- 选择驱动、读取通道、拖动 Wires 节点和保存连线需部署对应服务并具备 `wires.admin` 权限。
- 双入口模式保留 `/admin/auth` 和 `/admin/console`。原 Web2 负责首页跳转，优先尊重站点自定义首页。设置 `kura.console.entry=web2` 可将默认首页切回 Web2。纯 React 模式提供旧入口书签跳转，不提供 GWT RPC。
- 普通组件条件写入、网络操作、密钥服务及其他模块的权限彼此独立。详见[功能对照](../../docs/react-console-20261220/compatibility.md)。

## 大配置的条件写入

两种发行版的 deb 均由本机管理服务和相应的页面组件组成。当前 YOFC Core 默认按每项 512 个属性或定义、单个字符串 16 KiB、总计 256 KiB 校验修订。超限且网关仍允许普通配置读取时，新版提供只读视图。没有修订号时不会猜测版本或使用无条件写入。

要复现实测的大图和 400 通道资产编辑，在相同源码基线构建含本次改动的 Core 配置模块，将其纳入测试运行集。下列设置放在该运行集的 Equinox 框架属性中，重启生效。只在已验证的 PID 或工厂 PID 上启用。

```properties
kura.configuration.revision.large.pids=org.eclipse.kura.wire.graph.WireGraphService,org.eclipse.kura.wire.WireAsset
```

此设置对上述服务的所有修订视图调用生效，包含 GWT。上限调整为 8192 个属性或定义、顶层单个字符串 256 KiB、总计 2 MiB。配置补丁仍最多 64 项，每个字符串最多 16 KiB。移除该属性并重启即可恢复默认限制。

### 千节点画布

进入 Wires 画布，搜索 PID 定位节点。拖动节点修改位置。在「关联连线」里可按名称或 PID 筛选目标，选择输入和输出端口并添加，已有连线可以移除。确认右上角的变更计数后点击「保存画布」。出现「已保存并核对」表示工作台读回了新版本，核对过所有节点坐标、端口数和连线。若提示冲突或结果不明，先重新读取确认，不要重复提交。重新读取会丢弃当前草稿。

- `GET /services/workspace/v1/topology` 返回 `layoutDelta` 与画布修订。取得修订且支持增量更新时，工作台向 `POST /services/workspace/v1/layout/delta` 提交 `revision`、`moves`、`added`、`removed`。沿用同源会话、XSRF 和 `wires.admin` 权限校验。
- Wires 根据已保存的成员和端口构造新图，校验坐标、端点、端口和重复连线，再用 Core 的配置计划校验同一画布修订。只提交图 PID，不创建、删除或覆盖资产。Core 使用现有快照策略，按需写入增量或完整快照。布局更新最多 4,096 个节点、4,096 条边，请求体最多 512 KiB。序列化后还必须满足现用的修订容量，节点上限不代表任意 4,096 节点图都能保存。
- 旧版全图接口继续保留图本身加最多 511 个成员的条件检查。新增、删除组件仍从原控制台操作。对应 [千节点实测与复测步骤](../../docs/wires-layout-20261219/README.md)。

`Workspace` 是可替换的数据接口，当前实现为同源本机会话。组件生命周期和文件交换由本机管理服务提供，详见[Web2 对照表](../../docs/react-console-20261220/compatibility.md)。没有改变快照格式。


## 目录、索引和页面缓存（react2）

- 目录使用 OSGi ServiceTracker 追踪注册、修改及注销。只保存服务引用上的目录元数据，按 PID 合并同一组件的多条注册。服务变化后，下次请求才重建驱动、资产及关联关系的有序视图。
- 网关首次读取组件的配置和修订，构造只含允许展示字段的通道索引。未取得修订时不缓存。缓存最多保留 32 个组件和 16,000 个字段。3 秒后再次读取修订，仅在修订一致时复用已有索引。同步配置事件、相关服务变化和写入会清空索引。GET 详情可带 `fresh=true` 强制重新生成。
- 每个登录会话最多在浏览器内存保留 32 个详情页，每页有效期 8 秒，按组件、查询和页区分。新修订淘汰旧页。显示 85 毫秒后预取相邻页，前台点击可复用进行中的预取。实时采样只读取当前页，编辑草稿独立保存，不进入缓存。
- 其他会话的变化可能在缓存期内暂时不可见。点击“重读”会放弃当前草稿并绕过两层缓存。保存时始终读取权威修订并使用条件写入。前端在重读、保存、登录切换或权限失败时清理缓存，重新聚焦窗口时清除已缓存的页面。

执行 `node --test kura-management-console/frontend/react/embedded/DetailPages.test.mjs` 可在工作空间根目录用 Node 24 检查前端缓存。本模块的 `build.sh` 会验证静态资源，构建 deb 时也会构建本机管理服务。原有压测只测首次点击，复测还应包含跨资产切换、连续翻页与强制重读。统计请求量时需计入后台预取。

## Wires 连线闪烁（react3）

打开本机工作台的 Wires 画布，右上角的“连线闪烁”默认开启。橙色表示最近约 420 毫秒有数据通过。点击开关可停用，页面隐藏时暂停，返回时恢复。数据稀疏时可以用节点目录定位后放大检查。静态画布或只读的大图也能查看推送。

- 登录并具备 `wires.admin` 权限后，由浏览器通过同源 fetch 携带会话和 XSRF 头访问 `GET /services/workspace/v1/activity`。服务端按 SSE 返回注释心跳和单行 JSON 数据。初始注释使 Jersey 提交响应，空闲的网关也能立即建立连接。每个流最长 45 秒，重新连接时重新校验授权。正常轮换前提供一次性的 SSE id。网关为旧订阅保留 2 秒未发送计数，新连接通过授权后携带 `Last-Event-ID` 认领，超时自动释放。此 ID 本身不授予访问权限。
- 首个订阅启用 OSGi WireAdmin 的 `WIRE_TRACE`，最后一个订阅结束时注销。每条记录只包含发送和接收 PID、两个端口号及合并计数。每个订阅约每 100 毫秒发送一个批次，最多 4,096 条不同连线。每个流在服务端使用一个请求线程，同一实例最多 12 个。没有浏览器订阅时不启用本组件的追踪。
- 只给已保存且当前可见的边叠加绘制，视口外或本地新建的连线不会闪烁。浏览器不因每条推送重建整张图，也不通过轮询读取通道值。支持系统“减少动态效果”设置。丢失连接后退避重试，最长等待 10 秒，401 和 403 不无限重试。
- 同权限的 `GET /services/workspace/v1/activity/status` 返回当前订阅数、是否正在监听、累计收到的有效事件数和各订阅累计溢出数。实时推送无持久化和历史重放，意外断网、重启和续期超时可能错过事件。它不提供审计保证。
- 在工作空间根目录运行 `node --test kura-management-console/frontend/react/embedded/*.test.mjs` 可检查前端缓存、SSE 分块解析、异常数据和端口匹配。构建本机管理服务时会执行 Java 索引、监听和订阅生命周期测试。测试用模拟触发器与安装包分开，生产部署无需它。

## 从网关创建服务

登录 `/console/#/services` 后按名称或 PID 搜索已有实例。管理员可通过「新建组件」选择已安装的工厂。带部署服务的站点可跳转到「安装部署包」。新工厂的名称和说明由网关提供，无需改动静态 Bundle。参见[服务安装与管理](../../docs/react-console-20261220/service-guide.md)。
