# Parallels 复测方法

目标是分别测量登录后首次进入目录、选中驱动、选中资产、进入 Wires 的耗时。性能路径使用真实 Jetty、Equinox、Web2、WireAsset 和浏览器。模拟器只提供内存数值，不能据此判断现场 PLC 通信速度。

## 准备隔离运行集

1. 使用独立测试实例，禁止覆盖已配对网关的配置。需要 2 vCPU、3 GiB 内存的 Ubuntu ARM64 环境以及已匹配的 YOFC Core 6、Wires 和[双入口工作台](../../bundles/org.eclipse.kura.web.react/README.md)。JVM 本轮设置为 `-Xms256m -Xmx656m`。在测试副本上配置增强的 Core 配置 Bundle 和两个允许放宽修订容量的 PID。基础兼容组恢复原 Core 配置 Bundle 和原配置。
2. 本次将网关软件树和 Equinox 配置复制到临时目录。以 kurad 用户用 systemd 的 `PrivateNetwork=yes`、`ProtectSystem=strict`、`PrivateDevices=yes` 和私有临时目录启动第二个 Kura。仅在该进程的挂载空间将副本绑定到应用和框架路径，使用副本的数据、日志、快照和模块清单。SSH 只在宿主回环端口 19443 转发到隔离实例的 443。也可以使用没有业务数据的专用测试 VM。
3. 在工作空间根目录构建模拟驱动。把输出仅加入测试实例的 OSGi 启动级别 4。双入口 UI 放在 6s，Wires 按包中的级别。确保模块真的加入测试实例启动清单。模拟器没有外部设备连接。新版驱动可将 INTEGER 试写值保存在内存里，重新创建驱动后恢复动态值。同一驱动下名称和寄存器都相同的点共享读数。试写前给目标点分配独立寄存器，例如在本测试场景中为首个点指定 40001，再将该点设为 READ_WRITE。物理 PLC 需另行验证。

```sh
export KURA_MAVEN_REPO="$HOME/.m2/repository"
B="$PWD/kura-management-ui/benchmarks/wires"
export NODE_PATH="$PWD/kura-management-console/frontend/react/node_modules"
export PERF="$(mktemp -d)"
sh "$B/build-driver.sh" "$PERF/simulator.jar"
```

4. 在空白测试实例的 GWT 完成初始改密，保存独立的测试模板 XML。模板需为可解析的快照，含可用测试账号的配置，不能已有同名模拟组件。模板和口令仅限当地测试使用，不归档。下例在含有 `template.xml` 的私有测试目录运行。只生成新文件，若目标已存在会退出。

```sh
python3 "$B/scene.py" template.xml regular.xml 80 4 20 --graph-drivers 16
python3 "$B/scene.py" template.xml large.xml 80 4 20 --large-first 400
for i in 0 1 2; do
  python3 "$B/scene.py" template.xml "boundary$((511+i)).xml" 102 4 4 --graph-drivers 16 --extra-drivers "$i"
done
```

5. 停止测试实例，保留原测试快照，将所选 XML 作为测试副本中时间戳最大的 `snapshot_N.xml`，确保 kurad 可读。每次切换数据集都从相同基线恢复，重新启动并确认组件注册完毕。模板本身会影响文件哈希。每组 GWT 和 React 共用同一次启动，中途不写入。切换条件前将上组结果另存。

## 比较和功能检查

在宿主机运行。需要本机 Chrome、管理中心的 Playwright 和一个仅包含隔离实例 admin 口令的 0600 文件。浏览器忽略测试实例自签证书，仅限隔离运行。每轮独立的浏览器上下文，每组 6 次含首轮预热，轮次 1 自动截图。脚本不会接受登录页或报错框作为加载成功。

```sh
export BENCH_PASSWORD_FILE="$PERF/benchpass"
cd "$PERF"
mkdir -p runs stock limits
# 加载 large.xml
node "$B/browser.cjs" gwt large 6 runs > runs/large-gwt.jsonl
node "$B/browser.cjs" react large 6 runs > runs/large-react.jsonl
# 切换到 regular.xml
node "$B/browser.cjs" react regular 6 runs > runs/regular-react.jsonl
node "$B/browser.cjs" gwt regular 6 runs > runs/regular-gwt.jsonl
python3 "$B/summarize.py" runs > runs/summary.json
```

将 3 个边界文件逐一加载，场景参数依次为 `limit511`、`limit512`、`limit513`，每个入口执行 2 轮。原配 Core 兼容组在 large 场景每个入口执行 6 轮，结果单独保存至 stock。只有四组计时全部完整、图元素数正确且浏览器无脚本异常时，汇总脚本才输出计时。预期拒绝的组不可混入。

以下脚本会修改仿真场景。先恢复增强配置并重新加载未修改的 large 数据集。只有测试端口、驱动工厂和数据规模一致时才继续。再次启动时保留刚才保存的快照。

```sh
export BENCH_SCENE=isolated-large BENCH_OUTPUT="$PERF/runs"
node "$B/verify.cjs" > runs/write.jsonl
# 重启隔离实例，等待服务就绪
node "$B/verify.cjs" --after-restart > runs/restart.jsonl
```

结束后关闭临时转发和测试实例，确认原服务、快照与安装包未变。清理独立副本、隔离账号文件与测试模板，只保留需要的证据。见[本次实测与截图](../../docs/wires-react-20261219/README.md)。

## 1,000 资产的实际连线推送测试

本节仅适用于隔离的合成数据网关，确保未连生产驱动、实际设备、外部订阅和云端。触发器会让真实 WireAsset 执行读取和向下游发送。双入口管理 UI 安装包不包含触发器。

1. 使用未添加模拟驱动的干净快照生成独立测试场景。在本目录运行 `python3 scene.py original.xml thousand.xml 250 4 30 --large-first 400`。总计 250 个模拟驱动、1,000 个资产、30,370 个通道和 750 条边。启动前复核服务任务上限和内存。原来 2,051 个任务的上限在高负载下不足。本次只对测试机的 kura.service 设置 `TasksMax=4096`。
2. 使用 `sh build-activity.sh /tmp/bench.sim.activity.jar` 构建。在停止测试实例后，把生成的包与已有模拟驱动放在同一测试 sibling 的 4s 目录，设置同样的属主与权限。模式文件为 `/opt/eclipse/kura/siblings/yofc-demo/activity.mode`，由 root 控制，初始内容为 off。再启动并等待驱动和资产全部注册完成。
3. 在本机 React 工作台打开 Wires，等待“连线闪烁 · 已连接”。触发器只接受本次测试的驱动工厂、资产命名、关联关系和数量。以 root 写入模式文件后生效。每轮先切换为 off 并等待在途事件排空。single 触发第一组一次，demo 低频轮转，sweep 每批轮转 25 组，burst 每批对 5 组各重复 10 次。每组预期经过三条边。实际速率受网关调度、驱动与运行时负载影响。
4. 分别核对控制台日志中的触发次数和失败数、订阅期间的服务端计数、浏览器收到的合并计数以及实际亮边。切换为 off 后画布应恢复，关闭并离开画布后订阅数应降为零。禁止将合并推送批数当成连线传输次数。
5. 退出测试时停用触发器。退役整套夹具前应保留当前场景回执。停止测试实例后移出触发器并恢复原始场景，再移除仅本实验使用的 systemd 设置并重载。不要在千资产场景仍运行时降低任务上限。
