# 构建、升级与回退

[操作手册](README.md) · [功能对照](compatibility.md) · [实测记录](verification.md)

## 选用哪一版

| 模式 | 打入 UI deb 的业务 Bundle | 入口与用途 |
| --- | --- | --- |
| **`react` 默认发行** | management.local、web.react | 直接进入 `/console/`。旧登录和控制台书签跳转到 `/console/#/`。不编译或安装 GWT，不提供 GWT RPC。 |
| **`dual` 双入口兼容** | management.local、web.react、web2、commons-csv | 仍使用旧页面定制或 GWT RPC 的站点。新版就绪后根地址默认进入 React，保留 `/admin/auth`。 |
| `web2` 历史构建 | management.local、web2、commons-csv | 仅维护旧应用。无需 Node.js 和 React 工作树，不在本轮两种交付包内。 |

三种模式是同一 Debian 软件包 `kura-management-ui` 的不同构建。只安装其中一个。共享服务导出 `org.eclipse.kura.management.local` 及 `org.eclipse.kura.management.local.remote` 1.0.0。后者让旧 GWT 适配器与本机 REST 共用证书申请、绑定及续期记录。请一起更换配套 Bundle，保留原网关申请目录、操作记录和 Agent 身份。Wires、Cloud、Deployment、Networking 由各自的附加包交付。网关本机不需要中心进程、数据库或 Node.js。

交付目录中，`SHA256SUMS` 覆盖两个系统附加包和三个业务部署包。`UI.sha256` 覆盖 `react/`、`dual/` 各一份 UI deb 和 `embedded/` 内的前端 ZIP。`DELIVERY.sha256` 覆盖完整目录。已有业务环境只需升级所选的 UI 包。上一轮独立验证的基础包保存在原交付目录。

版本末尾 `+react10.pure` 表示纯 React，`+react10.dual` 表示双入口。开发构建另带 `~git` 和时间戳。两种构建使用独立目录，各站点只订阅选定的一种。相同上游版本和时间戳时，Debian 对 `.pure` 的排序高于 `.dual`。不同时间戳的开发包先按时间排序。请明确选择文件，切勿靠目录中“最新”或 `*.deb` 的顺序选版。

本次只更新网关本机功能。2026-12-20 首轮交付的 `center/` 是独立的中心浏览器资源包，含 `index.html` 与 `assets/`，需配套中心后端和原有 HTTPS 入口。更新中心时将两者作为同一版静态目录部署，使用现有中心发布流程保留原数据库、证书和 Agent 通道。此 ZIP 不能替代中心服务镜像，也不安装到网关。只体验本机时无需部署中心。

## 1　准备受控的前端制品

工作空间使用相邻检出的 `kura`、`kura-management-ui` 和 `kura-management-console`。准备 JDK 21、Maven 3、Python 3、`ar`、Node.js 24.15.0 和同一份 YOFC Maven 缓存。以下均在多仓库根目录执行。已有制品时，加装业务模块请看「安装 YOFC 服务的前置模块」，更换控制台请看第 3 节。使用已核验的前端 ZIP 构建时，只需设置对应的两个环境变量，无需在构建机安装 Node.js 或检出中心前端。独立构建前要先安装匹配的公共 parent、BOM、Core API 和所需依赖。

```sh
export KURA_MAVEN_REPO="$HOME/.m2/repository"
export FRONTEND="$PWD/kura-management-console/frontend/react"
export ARCHIVE_DIR="$(mktemp -d)"
(
  cd "$FRONTEND"
  npm ci
  KURA_BROWSER_CHANNEL=chrome npm run test:embedded
  npm run build:embedded -- --out "$ARCHIVE_DIR"
)
```

使用系统 Chrome 时指定 `KURA_BROWSER_CHANNEL=chrome`。已安装 Playwright 自带 Chromium 时可省略该变量。普通 `npm run build` 构建中心入口。内置入口从 `embedded/index.html` 启动，资源基址为 `/console/`。独立 ZIP 包含 `index.html`、带哈希的资源和逐文件摘要清单。部署到其他构建机时，应通过可信发布记录传递整包摘要。

```sh
export KURA_EMBEDDED_ZIP="$(find "$ARCHIVE_DIR" -type f -name 'yofc-console-*.zip')"
export KURA_EMBEDDED_SHA256="$(cut -d' ' -f1 "$KURA_EMBEDDED_ZIP.sha256")"
```

上面两项只适用于本次生成的独立目录。使用外部归档时，直接指定受信任制品的绝对路径和已核对的 64 位十六进制 SHA-256。ZIP 摘要错、清单不一致、重复路径或不允许的资源均会中止。打 deb 前另核对刚生成的 React JAR。未显式指定 ZIP 时，构建脚本从相邻的前端源码重新构建，可用 `KURA_CONSOLE_FRONTEND` 修改源码路径。

## 2　构建发行包或开发运行集

### 只构建基础发行

从工作空间根目录执行下列命令。此模式保留标准 sibling，跳过 `kura-yofc-runtime`、`yofc-iot` 和开发运行集，无需定制 PLC4X。客户包不参与控制台菜单、工厂或字段定义的编译。网关安装什么模块，就从当前已注册的工厂读取相应信息。

```sh
(cd kura && KURA_BUILD_SCOPE=base BUILD_DOCKER=0 ./build-all.sh)
```

`BUILD_DOCKER=0` 关闭镜像打包。若跨平台编译 Linux 原生工具，仍需相应的工具链或经检查的匹配制品。镜像构建使用的基础模式会为 ARM64 和 AMD64 同时指定 `-Ddist.dp.skip=true`。本轮未构建镜像。

### 构建完整工作空间


完整工作空间默认构建纯 React。先把定制 PLC4X 产物安装到同一缓存。确认没有进程使用待清理的构建目录。以下命令选一条，每次构建后先将包和摘要归档到对应目录。

```sh
# 默认发行版
(cd kura && BUILD_DOCKER=0 ./build-all.sh)

# 双入口兼容版
(cd kura && BUILD_DOCKER=0 KURA_UI_MODE=dual ./build-all.sh)
```

`BUILD_DOCKER=0` 关闭最终镜像阶段。跨平台编译其他原生组件仍可能需要容器工具。完整构建默认跳过测试，执行常规测试加 `RUN_TESTS=1`，集成测试再加 `RUN_IT=1`。

单独构建 UI 时，从多仓库根目录执行。脚本会校验输出的包名、版本、Bundle 集合和静态资源清单。三种版本都检查成包后的 JAR，要求它们是 `/opt/eclipse/kura/siblings/management-ui/6s/` 下的普通文件，属主和属组为 `root:root`，权限为 `0644`。

只需复核权限校验逻辑时，运行 `python3 -B kura-management-ui/distrib/src/test/test_verify_console_deb.py`。校验实际安装包时，使用下方的构建脚本或 `verify_console_deb.py`。

```sh
ui=kura-management-ui/bundles/org.eclipse.kura.web.react/build.sh
# 默认生成纯 React 的本地开发包
WITH_REACT_DEB=1 "$ui"

# 需要无快照时间戳的发行格式时，选用以下一条
WITH_REACT_DEB=1 "$ui" -DreleaseBuild
WITH_REACT_DEB=1 KURA_UI_MODE=dual "$ui" -DreleaseBuild
```

直接运行 UI 根 POM 也默认生成纯 React。兼容版在 Maven 命令加 `-Pweb2-compat`，校验命令加 `--mode dual`。仅维护历史 Web2 时使用 `-Dkura.ui.reactOnly=false` 和 `--mode web2`。`KURA_UI_MODE` 由脚本读取，原生 Maven 使用上述参数。

```sh
mvn -B -Dmaven.repo.local="$KURA_MAVEN_REPO" -f kura-management-ui/pom.xml clean install
python3 kura-management-ui/distrib/src/test/verify_console_deb.py \
  kura-management-ui/distrib/target/deb/kura-management-ui_*.deb
```

安装包输出在 `kura-management-ui/distrib/target/deb/`。切换模式会清理该目录。开发运行集 `kura/kura-dev-runtime/run.sh` 也默认使用纯 React。兼容版加 `--ui dual`。复用已组装的双入口目录时用 `--no-build --ui dual`。不要清理正在运行的开发目录。

### 从 IntelliJ IDEA 调试业务

1. 在 IDEA 的 Maven 面板启用 `workspace`，确认项目 SDK、Maven 和调试 JRE 使用 JDK 21，Maven 使用同一缓存。选择项目共享配置 **Kura macOS** 或 **Kura macOS Dual**，点击 Debug。
2. 默认配置只加载 React。Dual 的 Maven 任务启用 `web2-compat` 和 `-Dkura.dev.ui=dual`，同时提供 [Web2 登录](https://localhost:8443/admin/auth)。两者均保留 YOFC 运行库和 6 个业务 Bundle，共用数据目录和运行集，切换前先停止当前进程。
3. 等待 Jetty 和 REST 会话服务就绪，访问 [本机 React 控制台](https://localhost:8443/console/)。开发目录首次初始化会生成本机自签名证书，核对证书后再登录。若指定过端口，以快照和 `kura-dev-runtime/target/runtime/launch.json` 中的端口为准。
4. 在「OSGi 清单」查看 `org.eclipse.kura.web.react` 和 `org.eclipse.kura.management.local`。打开「服务 → 新建组件」核对已注册的工厂。调试完成先停止运行，再组装下一套运行集。

![JDK 21 隔离调试时的 React 登录页，图中 38443 是测试端口，默认地址使用 8443](images/site-idea-login.png)

![完整调试环境中，React 从运行中的客户 Bundle 读取 MQTT 工厂](images/site-idea-factory.png)

### 登录与端口配置

以本机调试快照为例，`HttpService` 决定 HTTP、HTTPS 及要求客户端证书的 HTTPS 各自监听哪些端口。React 登录还需要 `RestService` 启用 `session.management.enabled` 和对应的认证方法。Web2 可以有自己的登录策略。

| 实际需求 | 入口和检查方法 |
| --- | --- |
| 密码登录 | 在 [8443 的 React 页面](https://localhost:8443/console/) 使用网关账号。检查 `https.ports`、`allowed.ports` 和 `auth.password.enabled`。 |
| 证书登录 | 在登录按钮下点击“前往证书登录端口 · 8444”，让浏览器出示网关信任的客户端证书，再点击“使用客户端证书登录”。证书主题的 CN 须对应已有网关账号。 |
| 找不到证书入口 | 在普通 HTTPS 端口检查 [authenticationInfo](https://localhost:8443/services/session/v1/authenticationInfo) 中的 `certificateAuthenticationEnabled` 和 `certificateAuthenticationPorts`。核对 `auth.certificate.enabled`、`https.client.auth.ports` 及 REST 允许端口。 |
| 访问 [8080](http://localhost:8080/console/) | `http.ports` 包含 8080 时页面可打开。若 `allowed.ports` 只有 8443、8444，HTTP 页面会提示“当前端口未开放登录”。HTTP 密码登录要求明确列入 8080，还会明文传输密码和管理请求。主密钥操作仍需 HTTPS。 |

REST 端口列表为空时沿用原 HTTPS 行为，HTTP 会话保持关闭。旧版 Core 未明确确认 HTTP 会话许可时，新页面也不会提交密码。代理转发信息不能代替网关实际使用的 TLS 连接。

若旧开发目录登录请求返回 404，检查 `RestService` 的 `allowed.ports`。当两种 HTTPS 各有一个监听端口，且缺少 REST 允许端口属性或仍用设备默认端口时，开发运行集会新增一份编号快照，将 REST 端口与 HTTPS 端口对齐。自定义限制和旧快照保留。已有证书但没有对应快照时，请先恢复配套文件或使用新的空开发目录。

## 安装 YOFC 服务的前置模块

**当前保留机已安装，无需重复操作。** 以下示例适用于已有兼容 Core 和 React、尚未安装这两个附加包的测试网关。操作前备份整机、核对包的来源和架构，确认没有未完成写入，并记录 Kura 的启动策略。若启用了只读 Equinox 缓存，停服后先按下节的缓存步骤移到备份目录。

在交付目录以 root 核对文件。只传输业务交付时，保持 `deb/`、`dp/` 和 `SHA256SUMS` 的相对目录关系。单独安装基础版无需 YOFC 运行库。

```sh
set -eu
sha256sum -c SHA256SUMS
dpkg-query -W kura-core kura-management-ui
test -z "$(dpkg --audit)"
set -- deb/kura-yofc-runtime_*.deb deb/kura-deployment_*.deb
test "$#" -eq 2
test "$(dpkg-deb -f "$1" Package)" = kura-yofc-runtime
test "$(dpkg-deb -f "$2" Package)" = kura-deployment
dpkg --no-act -i "$1" "$2"
systemctl is-enabled kura
systemctl is-active kura
```

确认模拟安装没有冲突、维护窗口已开始后，在同一终端执行以下操作。使用过启动缓存时，先在停服后完成备份。检查失败时保留现场与原软件包，先排查依赖、运行日志及 `dpkg --audit` 输出。

```sh
systemctl stop kura
if test -d /var/cache/kura-startup-v1; then
  backup=$(mktemp -d /var/backups/kura-addons.XXXXXXXX)
  mv /var/cache/kura-startup-v1 "$backup/old-cache"
  echo "$backup"
fi
dpkg -i "$1" "$2"
test -z "$(dpkg --audit)"
systemctl start kura
systemctl is-active kura
dpkg-query -W kura-yofc-runtime kura-deployment
```

服务正常后，按[在网关上安装和管理服务](service-guide.md)逐个上传三个 `.dp` 文件。只读启动缓存应从固定的模块集训练。含动态部署包的现场保留常规启动方式，原缓存仅供回退时核对。


## 3　升级现有 Debian 网关

保留机当前使用 `kura-core 6.0.0+api2~git20261220171154.a533ae7-1` 和 `+react10.pure`。本节仅供需要更新 UI 的其他站点使用。其他网关先核对体系结构、Java 版本、已安装附加包和站点配置。已具备匹配 Core 时可只升级 UI。批量文件功能要求 Core 提供 `SnapshotImportService`。上一版 Core 配合新 UI 可使用实例管理，缺少批量服务时不显示旧格式交换入口。使用完整保留的网关快照或等效备份作为回退点，包含原软件包、身份、密钥、业务数据、快照和增量链。勿用浏览器导出的 XML 替代。

1. 在交付目录核对 `SHA256SUMS` 和可信交付记录，查看 `dpkg --audit` 和当前包版本。网关维护会中断 Kura。确认没有待决的配置、网络、部署包或密钥操作。
2. 如果启用了只读 Equinox 缓存，停服后先把原缓存移至私有备份目录，记下原 JVM 配置和启用状态。切勿让运行中的进程使用一半新一半旧的缓存。
3. 如果站点需要更新 Core，先用该站点的适配包单独完成 Core 的配置，再装 UI。UI 对 `kura-core-osgi-api2` 有 Pre-Depends 要求。一次 `dpkg -i` 同时传入两包可能在 Core 未配置时拒绝 UI。
4. 仅在检查通过后恢复服务，核对原有自动启动设置、快照、Agent 配对和原书签。仅在固定 Bundle 集合、无动态部署包且满足训练条件时重建缓存。详见工作空间 `kura/docs/startup-performance.md` 的只读缓存步骤。

下面以已安装匹配 Core 的测试网关升级纯 React 为例。在交付目录中使用 root 操作。开始前确保已核对签收来源、建立整机回退点并检查无未决写入。一次只传入一份 deb，保留服务原有的开机策略。兼容版请把 `react/` 和 `.pure` 一起替换成 `dual/` 和 `.dual`。

```sh
set -eu
sha256sum -c UI.sha256
set -- react/kura-management-ui_*+react10.pure_all.deb
test "$#" -eq 1 && test -f "$1" || exit 1
test "$(dpkg-deb -f "$1" Package)" = kura-management-ui
dpkg --compare-versions "$(dpkg-deb -f "$1" Version)" gt "$(dpkg-query -W -f='${Version}' kura-management-ui)"
test -z "$(dpkg --audit)"
dpkg-query -W kura-core kura-management-ui
systemctl is-enabled kura
test "$(dpkg-query -W -f='${Status}' kura-core)" = "install ok installed"
systemctl stop kura
trap 'systemctl start kura' EXIT
if test -d /var/cache/kura-startup-v1; then
  backup=$(mktemp -d /var/backups/kura-ui.XXXXXXXX)
  mv /var/cache/kura-startup-v1 "$backup/old-cache"
  echo "$backup"
fi
dpkg -i "$1"
test -z "$(dpkg --audit)"
systemctl start kura
trap - EXIT
systemctl is-active kura
dpkg-query -W kura-core kura-management-ui
```

发生错误先核对已配置的包、安装日志和 `dpkg --audit`。若 Core 已完成配置且 UI 仍为旧版，只需继续安装待升级的 UI。服务为 active 后还要等待 HTTPS 会话接口和实际页面就绪。

## 4　配置入口和写入权限

双入口构建中，原 Web2 的首页处理器负责重定向。站点自定义首页优先。React 资源、共享服务和本机会话均就绪后才将默认入口指向新版。需要优先显示 Web2 时，在部署使用的持久化 Equinox 框架属性中设置 `kura.console.entry=web2` 并重启。不要只改每次启动会重建的缓存目录。纯 React 版会忽略遗留的 `kura.console.entry=web2`。只有实际安装 Web2 后该选项才生效。

**普通服务**　从 `+react10` 开始，本机 `kura.admin` 可直接创建、配置和删除已注册的普通工厂实例。现有实例也适用。服务端依据当前服务目录、工厂、权限和配置修订检查读写。服务单例仅可修改支持的字段。无需为新 PID 修改 `config.ini` 或重启 Kura。

**从旧版升级**　旧属性 `kura.local.configuration.update.pids` 不会限制常规服务，也不能扩大普通服务的管理范围。若原配置专为临时服务实例设置，维护时可备份后移除对应项。请先核对其他用途，某些服务目录以外的旧配置、旧快照文件中的单例导入仍使用明确授权。不要删除用途不同的大配置容量设置。

**独立权限**　账号、网络、身份、密钥、SSL、Wires 等继续使用专用入口。管理中心经 Agent 发起的远程写入沿用独立权限。本机修改不会自动开放远程配置。

以下配置单独控制 Core 生成大修订视图的范围，供已验证的千节点图和大资产使用。

```properties
kura.configuration.revision.large.pids=org.eclipse.kura.wire.graph.WireGraphService,org.eclipse.kura.wire.WireAsset
```

提高大配置容量不会开放任意组件写入。原画布读写仍要求 `wires.admin` 和相应图服务。新增的实例管理及文件交换要求本机 `kura.admin`，使用 `local/v1/features` 中的 `components` 和 `exchange` 判定。旧文件导入按已安装工厂审核实例，普通单例还要求明确的 PID 写入授权。

## 5　从浏览器和命令行验收

- 打开 `/console/`，确认登录、设备信息、配置目录、单个 PID、刷新深链接和退出均正常。检查 `/admin/auth` 是否符合所选模式。双入口版确认新旧入口显示相同的密钥状态。
- 在开发机执行独立浏览器检查。默认只检查登录页。附加管理员账号和受保护的密码文件可检查业务页面和退出。证书已受信任时无需额外参数。测试环境可另指定经独立核验的 `--spki-file`，内容为网关公钥 SHA-256 的 Base64 表示。
- `--check-migration` 在管理员会话中打开普通服务、新建组件、实例目录和快照导入弹窗，检查回执入口。已安装驱动和资产页时也检查两个新建弹窗。指定可编辑的预期拓扑时，还打开管理节点和 Wires 快照弹窗。不会填写或上传文件。
- `--check-parity` 只读检查设备诊断、线程堆栈、系统事件、安全维护、密钥库服务，以及可用的远程管理与驱动描述。建议用本机管理员账号运行。实机选装服务和硬件验证范围见[验证与限制](verification.md)。
- `--check-maintenance` 只读检查 SSL 目录和实例、日志来源与分页、脚本语言列表。请使用有权限的账号。
- `--expect-graph 1000-750 --check-push` 只用于确实有 1,000 个节点、750 条边且正在产生流量的场景。它会等待一次约 45 秒的 SSE 续接并核对新事件和画面帧。其他场景请省略这两个参数或换成实际规模。

```sh
cd "$FRONTEND"
KURA_BROWSER_CHANNEL=chrome npm run check:embedded -- \
  --url https://10.211.55.55 \
  --username admin --password-file "$KURA_LOGIN_FILE" \
  --check-migration --check-maintenance --check-parity --expect-graph 1000-750 --check-push
```

仅传文件路径，不把密码拼到命令行。测试脚本限制为网关同源，写方法仅放行登录与退出。它不需要 GWT 元素。默认按纯 React 检查。双入口版需显式加 `--mode dual`。在纯 React 版中，`/admin/auth` 与 `/admin/console` 返回 302 到 `/console/#/`，`/admin/login/loginInfo` 返回 404。

### 验证双入口证书申请

只在可丢弃的测试副本中验证写入。准备同一浏览器配置下的一个 Web2 和两个 React 标签页，均使用同一 HTTPS 地址和管理员账号。先打开两个入口的「远程管理」，确认申请目录可用，且没有未判定的申请。保留机无需执行这组写操作。

1. 两个 React 标签填写同一测试网关 ID，同时确认生成。网络记录中只有一个 `POST /services/local/v1/remote/action` 会提交 `prepare`，两个标签保留同一个原申请编号。Web2 也应读到这个编号。
2. 在 Web2 刷新已保存的申请，按编号核对文件。再次生成前先显式确认原申请。反向从 Web2 发起一份测试申请，刷新 React，核对同一编号和公开申请。
3. 两个入口分别下载同一份 CSR，对齐换行后核对内容。不要复制私钥。正式测试还在浏览器端拦下成功响应，核对刷新恢复过程。任何不确定的请求都按原编号查证。

## 6　回退

- **临时换入口**。双入口版直接访问 `/admin/auth`。只想恢复旧首页时设置 `kura.console.entry=web2`，无须回退业务数据。
- **更换 UI 包**。纯 React 模式需要恢复旧 GWT 客户端或站点资源时，部署与该 Core 匹配且允许升级的双入口版本。核对 Debian 版本排序和本机管理服务版本。上述升级示例会拒绝降级。若兼容包的版本较低，请先准备匹配的较新构建或使用升级前的回退点。原皮肤目录中被 dpkg 标为 `obsolete` 的图标可保留，切勿删除整个目录或覆盖站点定制。
- **恢复运行环境**。若 Core、配置记录格式、密钥或数据也需要回退，优先使用同一时点的完整网关快照。先保全升级后的业务变更。新版批量导入会生成旧 Core 无法解释的 `import` 操作记录。旧版 Core 的回滚记录上限较低，不可直接把含大量 PID 的新回滚记录交给它。不要删除未决请求、操作记录或增量快照来绕过启动保护。
