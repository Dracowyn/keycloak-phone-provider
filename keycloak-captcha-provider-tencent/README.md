# Keycloak 腾讯云验证码模块

`keycloak-captcha-provider-tencent` 为 `keycloak-phone-provider` 提供腾讯云验证码 2.0（`DescribeCaptchaResult`）后端校验与前端配置接口。整体部署流程、频控与安全边界见根目录 [README.md](../README.md) 与 [API.md](../API.md)。

## 能力与依赖

- **SPI 注册**：实现 `CaptchaServiceProviderFactory`（provider ID：`tencent`）与 `RealmResourceProviderFactory`（资源路径前缀：`tencent`）。
- **依赖与运行环境**：
  - `keycloak-phone-provider` 核心模块（需一并部署）
  - `com.tencentcloudapi:tencentcloud-sdk-java-captcha`（3.2.29；fat jar 已排除 Keycloak 运行时自带的 `gson`、`commons-lang3`、`commons-io`、`commons-logging`）
  - Keycloak 26.x（当前基线 26.8.4，Java 17 编译目标，推荐 Java 21 运行）

## 配置说明

### 1. `conf/keycloak.conf`（推荐）

```properties
# 四个必填项（缺任一项或为空白时，启动打 ERROR，运行时校验一律拒绝）
spi-captcha-service-tencent-secret-id=<腾讯云SecretId>
spi-captcha-service-tencent-secret-key=<腾讯云SecretKey>
spi-captcha-service-tencent-captcha-app-id=<验证码应用ID>
spi-captcha-service-tencent-app-secret-key=<验证码应用密钥>

# 可选项（以下为默认值）
spi-captcha-service-tencent-endpoint=captcha.tencentcloudapi.com
spi-captcha-service-tencent-allow-disaster-ticket=false
spi-captcha-service-tencent-fallback-on-error=false

# 仅在 providers/ 同时部署了多个人机验证模块时才需要显式指定默认实现（注意是双连字符 --）
# spi-captcha-service--provider=tencent
```

### 2. 环境变量

```bash
export KC_SPI_CAPTCHA_SERVICE_TENCENT_SECRET_ID=<腾讯云SecretId>
export KC_SPI_CAPTCHA_SERVICE_TENCENT_SECRET_KEY=<腾讯云SecretKey>
export KC_SPI_CAPTCHA_SERVICE_TENCENT_CAPTCHA_APP_ID=<验证码应用ID>
export KC_SPI_CAPTCHA_SERVICE_TENCENT_APP_SECRET_KEY=<验证码应用密钥>

# 可选
export KC_SPI_CAPTCHA_SERVICE_TENCENT_ENDPOINT=captcha.tencentcloudapi.com
export KC_SPI_CAPTCHA_SERVICE_TENCENT_ALLOW_DISASTER_TICKET=false
export KC_SPI_CAPTCHA_SERVICE_TENCENT_FALLBACK_ON_ERROR=false

# 多个人机验证模块并存时指定默认实现（双连字符对应双下划线 __）
# export KC_SPI_CAPTCHA_SERVICE__PROVIDER=tencent
```

### 3. 启动命令参数

```bash
"$KEYCLOAK_HOME/bin/kc.sh" start \
  --spi-captcha-service-tencent-secret-id=<腾讯云SecretId> \
  --spi-captcha-service-tencent-secret-key=<腾讯云SecretKey> \
  --spi-captcha-service-tencent-captcha-app-id=<验证码应用ID> \
  --spi-captcha-service-tencent-app-secret-key=<验证码应用密钥>
```

> 多个人机验证模块并存时，`spi-captcha-service--provider` 属于构建期选项，修改后须重新执行 `kc.sh build`。若只部署了本模块，不需要配置该项。

### 配置键一览

| 配置键（`keycloak.conf`） | 必填 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `spi-captcha-service-tencent-secret-id` | 是 | 无 | 腾讯云 API SecretId |
| `spi-captcha-service-tencent-secret-key` | 是 | 无 | 腾讯云 API SecretKey |
| `spi-captcha-service-tencent-captcha-app-id` | 是 | 无 | 验证码应用 ID，须可解析为长整数（`Long`） |
| `spi-captcha-service-tencent-app-secret-key` | 是 | 无 | 验证码应用密钥 |
| `spi-captcha-service-tencent-endpoint` | 否 | `captcha.tencentcloudapi.com` | 腾讯云验证码 API endpoint |
| `spi-captcha-service-tencent-allow-disaster-ticket` | 否 | `false` | 在同时提交非空 `ticket` 与 `randstr` 的前提下，是否放行前端 SDK 加载失败时本地生成的 `trerror_`、`terror_` 前缀容灾票据。设为 `true` 时启动打 WARN，任何人都能构造匹配前缀绕过人机验证，只在已有短信侧频控时按需开启 |
| `spi-captcha-service-tencent-fallback-on-error` | 否 | `false` | 仅对调用腾讯云接口抛出的 `TencentCloudSDKException` 生效，决定是否放行。`captchaAppId` 格式非法（`NumberFormatException`）一律拒绝，且与容灾票据开关相互独立 |
| `spi-captcha-service-tencent-captcha-type` | 否（已废弃） | 协议固定 `9` | 旧配置不再控制请求参数，`DescribeCaptchaResult` 固定传 `CaptchaType=9`。未配置或为 `9` 不告警，其他值（含非数字）仅在运行时校验触发时打 WARN |

**行为边界：**
- **必填项 fail-closed**：四个必填键缺任一项（未配置或空白）时，启动记录 ERROR，校验一律返回不通过（发码接口返回 `CAPTCHA_REQUIRED`，已启用的机密客户端凭密钥豁免除外）。
- **验证码类型在腾讯云控制台配置**：滑块、文字点选、图形点选等由验证码应用自身决定，`CaptchaType=9` 是接口协议固定值，不是类型枚举。
- **多模块切换**：与 `geetest`、`recaptcha` 并存时，通过 `spi-captcha-service--provider=<tencent|geetest|recaptcha>` 选定默认实现并重新执行 `kc.sh build`。未指定时发送接口拒绝请求，配置接口返回 500。

## 构建与部署

在仓库根目录执行构建（不要单独进子目录直接 `mvn package`，除非本地仓库已安装父 POM 与核心模块）：

```bash
# 全量构建全部模块
mvn -B clean package

# 或只构建核心模块与本模块
mvn -B -pl keycloak-captcha-provider-tencent -am package
```

构建产物会汇总到根目录的 `target/providers/`。将核心模块与本模块复制到 Keycloak 并重建：

```bash
cp target/providers/keycloak-phone-provider.jar "$KEYCLOAK_HOME/providers/"
cp target/providers/keycloak-captcha-provider-tencent.jar "$KEYCLOAK_HOME/providers/"
"$KEYCLOAK_HOME/bin/kc.sh" build
```

## REST 接口与验证流程

### 获取前端配置

支持 `GET`、`POST`、`OPTIONS`，不强制登录。CORS 按当前客户端 `Web Origins` 通配匹配（无客户端上下文或来源不匹配时不输出 CORS 头，且不设置 `Access-Control-Allow-Credentials`，详见 [API.md](../API.md#共用认证方法与-cors)）：

```http
GET <base-url>/realms/<realm>/tencent/code
POST <base-url>/realms/<realm>/tencent/code
```

配置齐全时返回 HTTP 200：

```json
{"type":"tencent","captchaAppId":"<腾讯云应用ID>"}
```

任一必填键缺失或为空白时，接口仍返回 HTTP 200，但会省略 `captchaAppId`：

```json
{"type":"tencent"}
```

前端应检查 `captchaAppId` 是否存在，不能只判断 HTTP 状态码。该接口读取当前默认的 `CaptchaService`，不会仅因请求 `/tencent/code` 就自动切换到本模块。

### 端到端校验流程

```mermaid
sequenceDiagram
    participant Frontend as 前端
    participant Keycloak as Keycloak
    participant Tencent as 腾讯云 API

    Frontend->>Keycloak: 1. GET/POST /realms/<realm>/tencent/code
    Keycloak-->>Frontend: 2. 返回 {"type":"tencent","captchaAppId":"..."}
    Frontend->>Frontend: 3. 加载腾讯云验证码 SDK 并完成交互
    Frontend->>Keycloak: 4. 随发码请求提交 ticket 与 randstr
    Keycloak->>Tencent: 5. 调用 DescribeCaptchaResult（CaptchaType=9，带客户端 remoteAddr）
    Tencent-->>Keycloak: 6. 返回 CaptchaCode（1 为通过）
    Keycloak-->>Frontend: 7. 继续区号、用户与频控检查并返回结果；未通过返回 CAPTCHA_REQUIRED
```

前端 SDK 加载失败时生成的容灾票据处理规则与风险说明见 [API.md#腾讯云验证码容灾票据](../API.md#腾讯云验证码容灾票据)。

## 核心类

均位于 `cc.coopersoft.keycloak.phone.providers.captcha.tencent`：

- `TencentCaptchaServiceImpl`：校验 `ticket` 与 `randstr`、识别容灾票据，调用 `DescribeCaptchaResult` 并提供前端配置。
- `TencentCaptchaServiceProviderFactory`：SPI 工厂，启动时校验必填项并对 `allowDisasterTicket=true` 打 WARN。
- `TencentCaptchaResource` / `TencentCaptchaResourceProvider` / `TencentCaptchaResourceProviderFactory`：暴露 `/realms/<realm>/tencent/code`（`GET`、`POST`、`OPTIONS`）。

## 参考文档

- [根目录 README.md](../README.md) 与 [API.md](../API.md)
- [腾讯云验证码控制台](https://console.cloud.tencent.com/captcha)（配置交互类型、应用域名白名单并获取 `CaptchaAppId` / `AppSecretKey`）
- [腾讯云 API 密钥管理](https://console.cloud.tencent.com/cam/capi)（获取 `SecretId` / `SecretKey`）
- [腾讯云验证码产品文档](https://cloud.tencent.com/document/product/1110/36334)
- [腾讯云 Java SDK 文档](https://cloud.tencent.com/document/sdk/Java)
- [Keycloak SPI 开发指南](https://www.keycloak.org/docs/latest/server_development/)
