# 共享打印台

在浏览器访问 `/jim` 即可查看打印机状态、上传文件、查看或取消活动任务。桌面和宽屏将上传区、队列并排显示，窄屏纵向排列。旋转屏幕只改变布局，已选择的文件和进行中的上传会保留。

```text
浏览器 → Cloudflare Worker（Vue 静态资源、同源 API）
       → Workers VPC Service → Spring Boot → CUPS → HP LaserJet 1020
```

## Worker 和 Vue

编辑 [frontend/wrangler.jsonc](frontend/wrangler.jsonc)。

| 配置项 | 用途 |
| --- | --- |
| `vars.ENTRY_PATH` | 默认 `/jim`，允许如 `/office/print` 的多段路径。页面、静态资源和 API 均位于入口下，其他路径返回 404。 |
| `vpc_services[0].service_id` | 将全零占位符替换为后端 HTTP VPC Service 的真实 ID。绑定名为 `VPC_SERVICE`。 |
| `vars.BACKEND_ORIGIN` | 后端源地址。协议应与 VPC Service 一致，使用 HTTPS 时主机名参与 TLS 校验。实际目标主机和端口由 Cloudflare 的 VPC Service 设置决定。 |
| `vars.POLL_INTERVAL_MS` | 页面自动刷新间隔，单位毫秒，最小 1000，默认 5000。 |
| `name` | Cloudflare Worker 名称。 |

Wrangler 的构建步骤会执行 Vite。使用 Node.js 22.12+（22.x）或兼容的更新版本，在本地检查代码和打包结果：

```sh
cd frontend
npm ci
npm test
npm run check:worker
```

`check:worker` 使用 Wrangler dry-run，仅本地打包。VPC 服务须由运行环境提供。详见 [Cloudflare VPC Services](https://developers.cloudflare.com/workers-vpc/configuration/vpc-services/)。

## Spring Boot 和 CUPS

默认配置位于 [backend/src/main/resources/application.yml](backend/src/main/resources/application.yml)。可以通过环境变量覆盖，或挂载外部 Spring Boot 配置文件至容器内 `/app/config/application.yml`。

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `SERVER_PORT` | `8080` | 后端监听端口 |
| `CUPS_HOST`、`CUPS_PORT` | `10.0.0.111`、`631` | CUPS 服务地址 |
| `CUPS_PRINTER` | `HP_LaserJet_1020` | CUPS 队列名 |
| `CUPS_USER` | `jim` | IPP 请求用户，也是启用认证时的用户名 |
| `CUPS_TLS` | `false` | 启用 IPPS 并校验服务端证书 |
| `CUPS_PASSWORD` | 空 | CUPS 需要 Basic 认证时通过运行环境注入，同时启用 TLS |
| `CUPS_TIMEOUT` | `30s` | 到 CUPS 的单次请求超时 |
| `PRINT_MAX_FILE_SIZE` | `20MB` | 单文件大小上限 |
| `PRINT_MAX_REQUEST_SIZE` | `21MB` | 整个表单上限，应包含 multipart 开销 |

默认使用内网 IPP。现场队列允许匿名查询；提交和取消权限取决于 CUPS 的操作策略。使用私有 CA 的 IPPS 时，将 CA 导入 JVM 信任库，挂载信任库，并通过 `JAVA_TOOL_OPTIONS` 配置 `-Djavax.net.ssl.trustStore=/挂载路径`。主机名需与证书匹配。

镜像不现场编译，直接使用本地打好的 jar。先用 Java 17 和 Maven 3.9 在 `backend` 目录打包：

```sh
cd backend
mvn package
```

然后在项目根目录构建镜像：

```sh
docker build -t shared-print-backend ./backend
```

也可以在本地直接运行：

```sh
cd backend
java -jar target/print-desk-1.0.0.jar
```

## 打印行为

- 支持 PDF、JPEG、PNG，按文件签名识别格式。后端流式发送 IPP Print-Job，转换与驱动由现有 CUPS 负责。
- 队列直接读取 CUPS 的活动任务。界面按照 CUPS 返回的顺序展示，任务结束后自动移出。取消时先检查任务是否属于配置的队列，再发送 Cancel-Job。
- 状态根据 CUPS 的 IPP 状态、原因和错误消息判断。设备报告断电或离线时显示“打印机关机 / 离线”。USB 打印机的电源状态取决于驱动能否上报；CUPS 显示空闲时，不能单凭此项确认物理电源。卡纸等故障会附带 CUPS 返回的原因。
- Worker 无法连接后端时显示“后端离线”；后端能响应而无法读取 CUPS 时显示“CUPS 通信异常”。上传通信中断后，先刷新队列确认是否已接收，再决定是否重新提交。
- 无登录模式下，能访问入口的人可以查看共享队列，并在 CUPS 允许的范围内取消其中的任务。入口路径用于路由，不具备身份验证作用。

## 判断 USB 打印机是否在线

在连接打印机的 Linux 主机上运行后端容器，添加只读挂载 `-v /sys:/cups-host-sys:ro`。路径可通过 `PRINT_USB_SYS_ROOT` 修改。必须挂载整个 sysfs 以便解析设备符号链接。后端从 CUPS 队列的 device-uri 读取 serial；也可通过 `PRINT_USB_SERIAL` 指定打印机 USB 序列号。

检测到对应 USB 设备且队列空闲时显示“打印机空闲”。能读取 USB 总线但找不到目标设备时显示“打印机关机 / 离线”。后端位于另一台主机时，请勿挂载那台主机的 sysfs；缺少打印机所在主机的设备信息时，页面显示“队列空闲 · 设备状态未知”。
