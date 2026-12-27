# github访问 (GitHub Access)

一个在 Android 手机上本地运行的 GitHub 线路优选工具。原理与 [zsh-cn/ghx](https://github.com/zsh-cn/ghx) 相同：解析 GitHub 相关域名的多个候选 IP，在本机实测后选最快的线路，再把域名解析或本地代理连接指向这条线路。不经过任何第三方加速服务器，不装 CA 证书，不做 TLS 中间人。


## 下载

- APK：[github-access-2.1.1.apk](https://github.com/isilakaxx/gh-pro/releases/download/v2.1.1/github-access-2.1.1.apk)
- Releases：https://github.com/isilakaxx/gh-pro/releases

## 功能

- **仅接管 DNS 的 VPN 模式**：通过 Android VpnService 把 DNS 请求接管到本机，GitHub 域名返回测速选出的最快 IP。
- **本地 HTTP 代理模式**：监听 `127.0.0.1:38457`，支持普通 HTTP 和 HTTPS CONNECT；GitHub 域名走测速选路，TCP 失败自动换 IP 重试，其他域名直连。
- **线路测速**：向上游 DNS 取候选 IP（223.5.5.5 / 119.29.29.29 / 8.8.8.8 / 1.1.1.1 + 内置兜底），先用 TCP 快速选路立即返回，后台再做 TLS 握手 + HTTP 状态校验并更新缓存。
- **App Craft Pro 空间液态光学界面**：四极柔光底场、清透玻璃卡片、同心圆角、深翡翠主按钮、悬浮玻璃 Dock、棱镜开屏、点击加速的水波扩散动效。

## 使用

1. 安装 APK，打开 App。
2. **DNS 加速**：点「开始加速」，允许 VPN 授权。GitHub 页面会通过本机 DNS 加速。
3. **本地代理**：点「启动代理」，把浏览器/工具的 HTTP 代理设为 `127.0.0.1:38457`（端口被占用会顺延，界面会显示实际端口）。
4. 不用时在 App 里点停止，或在通知栏点「停止」。

Ubuntu 里使用本地代理：

```bash
export http_proxy=http://127.0.0.1:38457
export https_proxy=http://127.0.0.1:38457
git config --global http.proxy http://127.0.0.1:38457
curl -x http://127.0.0.1:38457 https://api.github.com/rate_limit
```

## 构建

不需要 Gradle。脚本使用本机已有的 aapt2、javac、d8（R8）、zipalign、apksigner：

```bash
./build.sh
```

依赖：

- JDK 17+（javac、keytool）
- aapt2、zipalign、apksigner、zip
- android.jar（默认 `/root/android-build/p33/android-33-ext5/android.jar`，可用环境变量 ANDROID_JAR 覆盖）
- R8/D8 jar（默认 `/root/android-build/r8.jar`，可用 R8_JAR 覆盖）

产物在 `build/ghx-mobile.apk`，用仓库里的 `debug.keystore` 签名（仅供测试安装）。

## 核心自测

```bash
javac -source 8 -target 8 -d build-test/classes \
  src/com/ghx/mobile/DnsMessage.java \
  src/com/ghx/mobile/DomainRules.java \
  src/com/ghx/mobile/Protector.java \
  src/com/ghx/mobile/UpstreamResolver.java \
  src/com/ghx/mobile/EndpointSelector.java \
  src/com/ghx/mobile/PacketCodec.java tools/SelfTest.java
java -cp build-test/classes SelfTest --live
```

## 文件

| 文件 | 说明 |
|---|---|
| `MainActivity.java` | WebView 宿主，加载 `assets/ui`，与 JS 桥接 |
| `UiBridge.java` | JS 与 Android 状态/操作桥接 |
| `GhxVpnService.java` | VpnService、TUN 读写、DNS 处理 |
| `GhxProxyService.java` | 本地代理前台服务与通知 |
| `LocalProxyServer.java` | 本地 HTTP/CONNECT 代理，GitHub 选路与 TCP 重试 |
| `EndpointSelector.java` | 候选 IP 测速、缓存、定期刷新 |
| `DnsMessage.java` / `PacketCodec.java` | DNS 报文和 IPv4/UDP 报文解析构造 |
| `DomainRules.java` / `UpstreamResolver.java` | 加速域名表和上游 DNS 转发 |
| `ui-appcraft/` | App Craft Pro 风格界面源码（HTML/CSS/JS） |
| `assets/ui/` | 打包进 APK 的同款界面资源 |

## 限制

- 只接管 DNS 或本地代理，不代理系统所有流量；不经过代理的程序仍走 DNS 加速。
- 当前网络把 `github.com` 全部 IP 阻断或 TLS 层重置时，本工具没有代理节点，只能等线路恢复或换网络；代理只能重试 TCP 连接失败，看不到 TLS 握手失败。
- 只返回 IPv4，对加速域名屏蔽 AAAA/HTTPS。
