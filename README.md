# Keycloak Phone Provider

Keycloak 手机号与短信认证 SPI 插件，支持手机号登录（含验证码与密码）、短信 MFA，以及手机号注册和凭据重置。本文面向部署运维与 realm 管理员。完整接口契约见 [API.md](./API.md)，版本变化见 [CHANGELOG.md](./CHANGELOG.md)。

## 目录

- [简介与来源](#简介与来源)
- [快速开始](#快速开始)
- [配置参考](#配置参考)
- [认证流程配置](#认证流程配置)
- [API 概览](#api-概览)
- [生产环境检查清单](#生产环境检查清单)
- [开发](#开发)
- [版本与升级](#版本与升级)
- [致谢](#致谢)

## 简介与来源

上游为 [cooperlyt/keycloak-phone-provider](https://github.com/cooperlyt/keycloak-phone-provider)。本项目基于上游 [`10.0.2` 分支](https://github.com/cooperlyt/keycloak-phone-provider/tree/10.0.2)（原面向 Keycloak 10.0.2）二次开发，现已持续适配至 Keycloak 26。

配套前端为 keycloak-phone-provider-frontend（[GitHub](https://github.com/Dracowyn/keycloak-phone-provider-frontend) · [Gitee](https://gitee.com/Dracowyn/keycloak-phone-provider-frontend)），基于 Keycloakify 11 的最小实现，1.0.0 对应本插件 2.4.x。登录主题 `phone` 由前端项目单独构建和安装，**本仓库的生产模块不附带 FTL 模板**，集成测试的 `phone-it` 主题仅用于测试。上游 Android 示例已迁移至 [KeycloakPhoneClient](https://github.com/cooperlyt/KeycloakPhoneClient)，其历史调用需按 [API.md](./API.md#前端迁移步骤) 核对后再使用。

### 已支持

| 能力 | 范围 |
| --- | --- |
| 短信发送 | 阿里云短信，支持按 realm 和验证码用途覆盖模板与签名 |
| 手机号认证 | 浏览器短信登录、手机号或密码登录（支持通行密钥）、直授手机号认证 |
| 短信 MFA | `OTP over SMS`、首次配置必需操作、签名免短信验证 Cookie |
| 用户开户与维护 | 手机号注册、手机号或邮箱注册、Everybody 自动开户、验证码绑定与解绑、凭据重置 |
| 人机验证 | 极验 v3/v4、腾讯云验证码；reCAPTCHA 仅做后端校验，前端配置接口不返回 siteKey |
| 区号与归属地 | 区号许可列表与前端选择配置、归属地黑名单检查 |
| 注册扩展 | 最简注册页面标记、从 `redirect_uri` 查询参数写入用户属性 |

### 不支持

| 能力 | 当前边界 |
| --- | --- |
| 开箱即用的多个生产短信服务商 | 当前只有阿里云生产发送实现。`dummy` 只输出日志，不发短信，新增发送商应参考阿里云模块的实现，不要把 dummy 当生产方案 |
| 内置生产登录主题 | 需单独部署前端项目提供的主题 |
| 完整 reCAPTCHA 前后端集成 | 后端可校验 `g-recaptcha-response`，但配置接口不返回站点密钥，且没有 POST 配置方法 |

### 兼容性

| 项目 | 要求 |
| --- | --- |
| Keycloak | 26.x，当前编译与集成测试基线为 26.8.4，其他小版本应在目标环境验证 |
| Java 编译目标 | Java 17（`release=17`） |
| Java 运行环境 | 推荐 Java 21。插件的编译目标不替代所选 Keycloak 发行版自身的 JVM 要求 |

## 快速开始

### 模块与 jar

根目录构建会把六个 provider jar 汇总到 `target/providers/`，文件名不带版本号。部署时按需选取，不要将该目录全部复制到生产环境。

| 模块 / jar | 用途 | 是否必需 |
| --- | --- | --- |
| `keycloak-phone-provider` / `keycloak-phone-provider.jar` | 核心 SPI、认证器、必需操作、短信 REST 与验证码持久化 | 是 |
| `keycloak-sms-provider-aliyun` / `keycloak-sms-provider-aliyun.jar` | 阿里云短信发送 | 生产发送使用阿里云时必需 |
| `keycloak-sms-provider-dummy` / `keycloak-sms-provider-dummy.jar` | 将验证码写入 info 日志，不发送短信 | 仅本地调试、联调和测试，生产不部署 |
| `keycloak-captcha-provider-tencent` / `keycloak-captcha-provider-tencent.jar` | 腾讯云人机验证及配置资源 | 按需，与前端选择保持一致 |
| `keycloak-captcha-provider-geetest` / `keycloak-captcha-provider-geetest.jar` | 极验 v3/v4 人机验证及配置资源 | 按需 |
| `keycloak-captcha-provider-recaptcha` / `keycloak-captcha-provider-recaptcha.jar` | reCAPTCHA 后端校验，配置接口不返回 siteKey | 按需，前端需自行集成 |
| `keycloak-phone-provider-it` / 无部署 jar | Testcontainers 集成测试，默认不加入构建 | 不部署，通过 `it` profile 启用 |

发送资源和各人机验证配置资源都只取当前默认的 `CaptchaService`，不会按请求路径或参数自动选厂商。最简单的做法是只部署一个人机验证模块，不要把三个模块全放进 `providers/` 并指望它们按 URL 各自匹配。

如果同时部署了多个模块，必须用 `spi-captcha-service--provider=<tencent|geetest|recaptcha>` 指定默认实现，否则发送接口拒绝请求（`CAPTCHA_REQUIRED`），配置接口返回 500。用 `spi-captcha-service--<id>--enabled=false` 禁用唯一一个已部署的实现，效果等同于未部署，会跳过人机验证。这两项都是构建期选项，修改后必须重新执行 `kc.sh build`（以 `start --optimized` 启动时不会自动重建）。

### 构建与安装

可直接从 GitHub Releases 下载对应版本的 provider jar，或安装 JDK 17+ 与 Maven 后在仓库根目录构建：

```bash
mvn -B clean package
```

以下以阿里云短信为例，`KEYCLOAK_HOME` 指向已安装的 Keycloak。只复制核心模块和实际用到的扩展模块，再执行 Keycloak 构建：

```bash
cp target/providers/keycloak-phone-provider.jar "$KEYCLOAK_HOME/providers/"
cp target/providers/keycloak-sms-provider-aliyun.jar "$KEYCLOAK_HOME/providers/"
# 按前端选型另行复制一个人机验证模块，并配齐该模块所需键。
cp keycloak-phone-provider/areacodes/areacode.json "$KEYCLOAK_HOME/conf/areacode.json"
"$KEYCLOAK_HOME/bin/kc.sh" build
```

如需配套登录页面，在前端项目中执行 `yarn build-keycloak-theme`，把产物 `dist_keycloak/keycloak-theme-phone-kc-26.jar` 一并复制到 `$KEYCLOAK_HOME/providers/` 后再执行 `kc.sh build`。完成后在 realm 设置（Realm settings）> 主题（Themes）> 登录主题（Login theme）选择 `phone`。该前端支持极验 v3/v4 与腾讯云验证码，不支持 reCAPTCHA，具体页面与限制见前端 README。不要把生产主题与测试主题 `phone-it` 混用。

### 最小插件配置

以下配置写入 Keycloak 的 `conf/keycloak.conf`，只覆盖插件本身，不替代数据库、主机名、TLS 等 Keycloak 基础服务配置。使用时把尖括号里的占位值替换为实际凭据、模板和签名，并将区号文件路径改为真实绝对路径。阿里云大写下划线键的保留原因见[配置命名例外](#配置命名例外)。

```properties
spi-phone-provider-config-sender-service=aliyun
spi-phone-provider-config-token-expires=300
spi-phone-provider-config-default-areacode=86
spi-phone-provider-config-areacode-config=/absolute/path/to/keycloak/conf/areacode.json
spi-phone-provider-config-area-locked=false
spi-message-sender-service-aliyun-access-key-id=<阿里云AccessKeyId>
spi-message-sender-service-aliyun-access-secret=<阿里云AccessKeySecret>
spi-message-sender-service-aliyun-DEFAULT_TEMPLATE=<短信模板ID>
spi-message-sender-service-aliyun-DEFAULT_SIGNNAME=<短信签名>
```

`sender-service=aliyun` 按 provider ID **不区分大小写**匹配。指定的实现未部署或拼错时会直接拒绝发送，不会回退到 `dummy` 或其他实现。不部署任何人机验证模块时会跳过人机验证；部署了人机验证模块但必填键不全时一律拒绝（受信机密客户端除外）。上述最小配置不包含完整防刷策略，上线前请逐项核对[生产环境检查清单](#生产环境检查清单)。

### 必须部署 areacode.json

| 项目 | 要求与失败表现 |
| --- | --- |
| 样例 | [keycloak-phone-provider/areacodes/areacode.json](./keycloak-phone-provider/areacodes/areacode.json) |
| 默认路径 | `./areacode.json`，相对 **Keycloak 进程工作目录**，不会自动查找 Keycloak 安装目录或 `conf/` |
| 推荐路径 | 在 `spi-phone-provider-config-areacode-config` 中填绝对路径，并保证 Keycloak 进程可读 |
| 内容 | JSON 数组，每项包含数字 `areaCode`、字符串 `countryCode`、语言到名称的映射对象 `name` |
| 未就位 | 文件无法读取或解析时，区号许可检查始终不通过。通过前置参数与人机校验的发码请求返回 `403 AREA_NOT_SUPPORTED`，`GET /sms` 返回 `500 INTERNAL_ERROR` |
| 默认区号 | 返回给前端的默认选择。自 2.4.1 起，表单提交（注册、手机号登录、重置凭据、短信 MFA 首次配置、直授及 form 格式发码请求）缺少区号或区号为空白时，服务端按它补齐。区号有值但不合格时照旧拒绝，JSON 请求不补齐，必须显式带 `areaCode` |

## 配置参考

常规键在 `keycloak.conf` 中使用下表的 kebab-case 写法；命令行形式在键前加 `--`，环境变量形式加 `KC_` 后将连字符改为下划线并全大写。例如 `spi-phone-provider-config-sender-service` 对应 `--spi-phone-provider-config-sender-service=aliyun` 与 `KC_SPI_PHONE_PROVIDER_CONFIG_SENDER_SERVICE=aliyun`。

### 配置命名例外

源码中有两组**不能机械转成 kebab-case** 的键：阿里云动态拼接的 `DEFAULT_TEMPLATE`、`DEFAULT_SIGNNAME` 及分层覆盖键，以及极验的 `fallback_on_error`（v3、v4 共用）。Keycloak 26 的 `Configuration.toDashCase` 会保留这类全大写与下划线，`keycloak.conf` 加载时也只添加 `kc.` 前缀。如果改写成 `default-template` 或 `fallback-on-error`，运行时不会命中配置。下表保留实际生效的精确键名。

这些例外键建议直接写在配置文件里。若必须用环境变量，可通过配置文件里的 `${变量名}` 引用，或用 `KC_<标识>` 与 `KCKEY_<标识>` 显式映射原始键，不要依赖普通的下划线自动转换。规则依据见 Keycloak 官方源码（26.8.1 起沿用）：[Configuration.java](https://github.com/keycloak/keycloak/blob/26.8.1/quarkus/runtime/src/main/java/org/keycloak/quarkus/runtime/configuration/Configuration.java) 与 [KcEnvConfigSource.java](https://github.com/keycloak/keycloak/blob/26.8.1/quarkus/runtime/src/main/java/org/keycloak/quarkus/runtime/configuration/KcEnvConfigSource.java)。

### 核心：phone-provider-config

下表列出 `ConfigService` 的全部配置键。归属地黑名单三项的组合行为见[归属地黑名单](#归属地黑名单)。

| 键名 | 默认值 | 说明 |
| --- | --- | --- |
| `spi-phone-provider-config-sender-service` | `dummy` | 短信发送 provider ID。生产显式设为 `aliyun` 并部署对应 jar，忽略大小写且不回退 |
| `spi-phone-provider-config-token-expires` | `300` | 验证码有效期，单位秒 |
| `spi-phone-provider-config-send-window-seconds` | `300` | 短信发送滚动窗口，单位秒，正整数 |
| `spi-phone-provider-config-send-ip-limit` | `20` | 同一 realm、同一客户端 IP 在窗口内的发送尝试上限，1～100 |
| `spi-phone-provider-config-send-session-limit` | `5` | 同一 realm、同一登录会话或登录前根认证会话在窗口内的发送尝试上限，1～100 |
| `spi-phone-provider-config-default-areacode` | `86` | 返回前端的默认区号。注意拼写是 `areacode`，不是 `area-code` |
| `spi-phone-provider-config-areacode-config` | `./areacode.json` | 区号许可列表文件路径，文件必须存在且可读 |
| `spi-phone-provider-config-area-locked` | `false` | 返回前端的区号锁定标记。服务端仍按列表校验请求区号，不强制要求等于默认值 |
| `spi-phone-provider-config-allow-unset` | `true` | 是否允许调用 `/sms/update-profile/unset`。允许时仍要求用户邮箱已验证 |
| `spi-phone-provider-config-allowed-write-clients` | `account-console` | 允许调用绑定、解绑接口的签发客户端（令牌 `azp`），英文逗号分隔、精确匹配，不支持通配符。不在名单内返回 `403 CLIENT_NOT_ALLOWED`。写成 `,` 表示全部拒绝（等号后留空会被 Keycloak 视作未配置而回到默认值） |
| `spi-phone-provider-config-location-verify` | `false` | 是否启用归属地黑名单检查 |
| `spi-phone-provider-config-location-appcode` | 未配置 | 归属地查询服务的 APPCODE |
| `spi-phone-provider-config-location-black-list` | 未配置 | 归属地黑名单，英文逗号分隔 |

### 阿里云短信

| 键名 | 默认值 | 说明 |
| --- | --- | --- |
| `spi-message-sender-service-aliyun-access-key-id` | 未配置 | 阿里云 AccessKeyId，需具备短信调用权限 |
| `spi-message-sender-service-aliyun-access-secret` | 未配置 | 阿里云 AccessKeySecret，仅保存在服务端 |
| `spi-message-sender-service-aliyun-DEFAULT_TEMPLATE` | 未配置 | 默认模板 ID。精确键名例外，保留大写与下划线 |
| `spi-message-sender-service-aliyun-DEFAULT_SIGNNAME` | 未配置 | 默认短信签名。同上 |
| `spi-message-sender-service-aliyun-<TYPE>_<KEY>` | 回退到 `DEFAULT_<KEY>` | 按验证码用途覆盖，占位部分使用源码要求的大写值 |
| `spi-message-sender-service-aliyun-<REALM>_<TYPE>_<KEY>` | 回退到 `<TYPE>_<KEY>` | 再按 realm 覆盖，realm 名先转大写 |

模板与签名分别按 **`<REALM>_<TYPE>_<KEY>` → `<TYPE>_<KEY>` → `DEFAULT_<KEY>`** 顺序取第一个非 `null` 值。`KEY` 为 `TEMPLATE` 或 `SIGNNAME`。`TYPE` 使用枚举名，不使用 REST 路径：

| TYPE | 用途 |
| --- | --- |
| `VERIFY` | 绑定号码、首次配置短信 MFA |
| `OTP` | 短信 MFA 与手机号直授 |
| `LOGIN` | 浏览器手机号登录 |
| `REGISTRATION` | 注册 |
| `RESET` | 重置凭据 |

模板参数固定提交 `{"code":"验证码"}`，不会把有效期作为模板参数发出。当前阿里云重发冷却为 60 秒，只有业务响应 `Code=OK` 才判定发送成功。国内区号 86 仅发送号码部分，国际号码拼接区号，不加 `+` 或 `00`。

### dummy

| 键名 | 默认值 | 说明 |
| --- | --- | --- |
| 无独立配置键 | 不适用 | 构造器不读取配置，通过核心 `sender-service=dummy` 选择。只把完整号码和验证码写入 info 日志，固定返回成功、冷却 60 秒，有效期沿用核心配置 |

仅用于本地或隔离测试。生产环境既不要选择 `dummy`，也不要部署该 jar。

### 腾讯云人机验证

| 键名 | 默认值 | 说明 |
| --- | --- | --- |
| `spi-captcha-service-tencent-secret-id` | 未配置 | 腾讯云 SecretId，必填 |
| `spi-captcha-service-tencent-secret-key` | 未配置 | 腾讯云 SecretKey，必填 |
| `spi-captcha-service-tencent-captcha-app-id` | 未配置 | 验证码应用 ID，必填且应可解析为长整数（`Long`） |
| `spi-captcha-service-tencent-app-secret-key` | 未配置 | 验证码应用密钥，必填 |
| `spi-captcha-service-tencent-endpoint` | `captcha.tencentcloudapi.com` | 腾讯验证码 API endpoint |
| `spi-captcha-service-tencent-allow-disaster-ticket` | `false` | 是否接受 `trerror_`、`terror_` 前缀容灾票据。设为 `true` 会接受任何人都能自行构造的前缀字符串，启动时打 WARN |
| `spi-captcha-service-tencent-fallback-on-error` | `false` | 捕获腾讯 SDK 异常时是否放行，与容灾票据开关相互独立 |
| `spi-captcha-service-tencent-captcha-type` | 未配置；协议固定为 `9` | 旧配置只在运行时校验触发且值非 `9` 时打 WARN，不改变请求。`CaptchaType=9` 是接口协议固定值，不代表滑块或点选类型 |

**四个必填键缺任一项（未配置或空白）时人机验证一律不通过**，发送接口返回 `CAPTCHA_REQUIRED`，启动时打 ERROR（受信机密客户端除外）。配齐后前端随发码请求提交 `ticket` 和 `randstr`。详细协议与容灾取舍见 [API.md](./API.md#腾讯云验证码容灾票据)，模块专项说明见 [keycloak-captcha-provider-tencent/README.md](./keycloak-captcha-provider-tencent/README.md)。

### 极验

| 键名 | 默认值 | 说明 |
| --- | --- | --- |
| `spi-captcha-service-geetest-id` | 未配置 | 极验应用 ID |
| `spi-captcha-service-geetest-key` | 未配置 | 极验密钥 |
| `spi-captcha-service-geetest-version` | `3` | 取 `3` 或 `4`，前端 SDK 与验证字段必须一致。源码仅在值为 `4` 时走 v4 |
| `spi-captcha-service-geetest-fallback_on_error` | `false` | **命名例外，保留下划线**。极验不可用时是否放行，v3、v4 共用。v3 下设为 `true` 时，register 失败的 challenge 进入宕机模式（只查三字段非空），默认拒绝。v4 下显式设为 `true` 时，仅连接失败、超时与极验 HTTP 5xx 放行，HTTP 4xx 与处理异常一律拒绝（连接超时 3 秒，读取超时 5 秒） |

**ID 或密钥任一未配置（或空白）时人机验证一律不通过**，发送接口返回 `CAPTCHA_REQUIRED`，启动时打 ERROR（受信机密客户端除外）。v3 的 `digestmod` 在源码中固定为 `md5`，不可配置。v3 初始化失败时的宕机模式与 v4 的异常回退都受上表 `fallback_on_error` 控制，默认均不放行。字段与响应结构见 [API.md](./API.md#人机验证配置)。

### reCAPTCHA

| 键名 | 默认值 | 说明 |
| --- | --- | --- |
| `spi-captcha-service-recaptcha-secret` | 未配置 | 后端向 `https://www.recaptcha.net/recaptcha/api/siteverify` 校验时使用的 secret。前端随发码请求提交 `g-recaptcha-response` |
| `spi-captcha-service-recaptcha-allowed-hostnames` | 未配置，必填 | 验证码所在页面的主机名，多个用英文逗号分隔，例如 `login.example.org,account.example.org`。不含协议、路径、端口或通配符 |
| `spi-captcha-service-recaptcha-min-score` | 有分数时 `0.5` | v3 最低分，0～1，等于阈值通过。显式配置后要求响应必须返回分数 |

使用 reCAPTCHA 时必须配置 `allowed-hostnames`（从 2.5.x 及更早版本升级到 2.6.0 前务必补齐）。校验只接受 siteverify 返回的完整主机名，忽略大小写，不自动包含子域。缺少 `secret`、`allowed-hostnames` 为空或 `min-score` 无效时，启动会记录 ERROR，校验一律不通过且不再请求 siteverify。受信机密客户端豁免不变。

v3 建议显式设置 `min-score`，确保缺少分数的响应也会被拒绝。v2 不要配置该键。`GET /recaptcha/code` 只返回 `type`，前端须自行提供 siteKey。

### 归属地黑名单

| 键名 | 默认值 | 说明 |
| --- | --- | --- |
| `spi-phone-provider-config-location-verify` | `false` | 开启时才查询。未配置 APPCODE 也不会拦截 |
| `spi-phone-provider-config-location-appcode` | 未配置 | 对 `https://ec8a.api.huachen.cn/mobile` 发起 APPCODE 认证查询 |
| `spi-phone-provider-config-location-black-list` | 未配置 | 英文逗号分隔。用每项去匹配查询结果 `data.isp` 的子串，项与结果均会去首尾空格 |

例如拦截运营商字段中含“虚拟”的号码：

```properties
spi-phone-provider-config-location-verify=true
spi-phone-provider-config-location-appcode=<归属地查询APPCODE>
# \u865a\u62df 即“虚拟”（properties 格式 Unicode 转义；建议用 kc.sh show-config 核对生效值）
spi-phone-provider-config-location-black-list=\u865a\u62df
```

命中黑名单时发送接口返回 `403 ILLEGAL_PHONE_NUMBER`。若查询、解析或黑名单匹配过程抛异常，插件只记日志并按未命中处理，不返回 `LOCATION_CHECK_FAILED`。启用时必须同时配好有效 APPCODE 和黑名单，不要把该机制当作查询失败即拒绝的强制风控。

## 认证流程配置

以下后台操作路径采用“中文（English）”写法，英文标签对应 Keycloak 26 管理后台。内置流程别名为 `browser`、`direct grant`、`registration`、`reset credentials`。

通用操作约定：
- 在身份验证（Authentication）> 流程（Flows）里通过操作（Action）> 复制（Duplicate）创建副本再修改，不要直接改内置流程。
- 添加执行器使用添加步骤（Add step），需求（Requirement）按各节要求设置。
- 绑定流程通过操作（Action）> 绑定流程（Bind flow）完成（Keycloak 26 已不再使用旧版 Bindings 标签页）。

### User Profile 属性声明

插件把号码写在用户属性 `phoneNumber`（如 `+86 13800138000`），把验证状态写在 `phoneNumberVerified`（`true` / `false`），按号码查用户时要求两者都满足。新 realm 的未托管属性策略默认禁用，未声明时这两个属性在管理后台和账户控制台里不可见，但不影响插件读写。

如果需要在管理后台或账户控制台看到号码，在 realm 设置（Realm settings）> 用户资料（User profile）> JSON 编辑器里，把下面两项**追加**到现有 `attributes` 列表，不要整段替换：

```json
{
  "name": "phoneNumber",
  "displayName": "${phoneNumber}",
  "multivalued": false,
  "permissions": { "view": ["admin", "user"], "edit": ["admin"] }
},
{
  "name": "phoneNumberVerified",
  "displayName": "${phoneNumberVerified}",
  "multivalued": false,
  "permissions": { "view": ["admin"], "edit": ["admin"] }
}
```

以上声明已在 Keycloak 26.8.2 实测通过。三种注册动作与 `/sms/update-profile` 绑定号码均能正常写入，用户通过账户控制台或 Account API 直接改这两个属性会返回 `error-user-attribute-read-only`，修改其他资料不受影响。

配置 User Profile 时需注意以下边界：
- **不要给用户编辑权限**。插件判断“已验证”只看 `phoneNumberVerified`，不核对当初验证的是哪个号码。如果用户能直接改 `phoneNumber`，就能绕过短信验证换号且保留原验证标记。用户改号只能走 `/sms/update-profile`。
- **不要把未托管属性策略设为「启用（Enabled）」**。该策略下用户可自行写入 `phoneNumberVerified`，邮箱注册表单里也能注入未经短信验证的号码。
- **不要加 `required` 或 `pattern` 等格式校验器**。注册表单会用同名字段提交不带区号的号码，校验器会让注册失败，而默认主题不显示只读字段的报错，页面上看不到原因。
- `displayName` 需要主题提供对应文案，没有时可直接填中文名称。
- 管理员在后台直接改号码时，`phoneNumberVerified` 不会自动失效，需由管理员自行维护。短信 MFA 不受该属性改动影响：发码和校验使用短信 OTP 凭据里登记的号码，只有用户经 `/sms/update-profile` 重新验证号码后凭据才会更新。
- 插件在该 realm 首次使用验证码服务时会检查上述危险配置（`phoneNumber` 或 `phoneNumberVerified` 对用户可编辑，或未托管属性策略为启用且两者任一未声明），命中时按 realm 打一次 ERROR 日志。每个进程每个 realm 只查一次，改完配置需重启才会重查。读不到 User Profile 配置时跳过。

### 浏览器短信 MFA

**前置条件：**
- 已部署短信服务、区号文件与配套主题，且已有可识别用户的浏览器登录步骤。
- 在身份验证（Authentication）> 必需操作（Required actions）注册并启用 `Configure OTP over SMS`（`CONFIGURE_SMS_OTP`）。如需资料更新入口，再启用 `Update Phone Number`。这些必需操作本身不发短信。

**步骤：**
1. 复制 `browser`，在完成用户名/密码等第一因子之后的表单子流程内添加 `OTP over SMS`（`sms-otp-authenticator`），设为必需（Required）。
2. 把它放在 `Username Password Form` 之后，不要放进按“用户已有凭据”才执行的条件子流程，否则未配置短信 MFA 的用户可能走不到首次配置。若只需要短信第二因子，停用副本中原有的 TOTP 要求，避免同时要求两种 OTP。
3. 需要调整免验证时长时，可配置该认证器的 `Cookie Max Age`（内部键 `cookie.max.age`），默认 3600 秒，缺失、非法或非正数都按默认值处理。
4. 通过绑定流程（Bind flow）绑定为浏览器流程（Browser flow）。

**运行时行为：**
- 用户未配置短信凭据时，认证器自动下发 `CONFIGURE_SMS_OTP`，验证码从 `/sms/verification-code` 获取。无号码或号码未验证的用户可绑定新号码并创建凭据，已有已验证号码的用户只能使用原号码。
- 凭据 provider ID 为 `sms-otp`，数据库存储类型为 `phone-otp`。
- 验证通过后签发的 `SMS_OTP_ANSWERED` 是绑定 realm、用户与凭据 ID 的签名 Cookie，不能靠手工改成 `true` 跳过验证。

**失败表现：**
- 首次配置提交与已有已验证号码不同的号码时，返回 `smsOtpPhoneNumberMismatch`，不修改号码与凭据，主题需提供该错误文案。
- 号码或验证码缺失、校验失败时，停留在 `login-sms-otp-config.ftl` 并回填号码（不跳转改号页）。
- 正常 MFA 校验失败停留在短信验证页。Cookie 若为旧版、伪造或跨用户签发，或者所绑定的凭据已删除，均不产生免验证效果。

### 浏览器手机号登录表单

**前置条件：**
- 配套主题提供 `login-with-phone.ftl` 或适配后的 `login.ftl`。
- 用户已有已验证手机号。表单短信必须从 `/sms/login-code`（类型 `LOGIN`）获取，不能混用直授的 `authentication-code`。

**步骤：**
1. 复制 `browser`，在表单子流程中替换原 `Username Password Form`，按需求选择一个必需（Required）认证器：
   - `Phone Credit Login Form`（`auth-phone-login-form`）：仅处理 `loginType=phone` 的手机号验证码登录。
   - `Phone Or Password Login Form`（`auth-phone-password-login-form`）：`loginType=phone` 时走手机号验证码，否则走账号 + 密码。账号默认只认用户名或邮箱，开启下文 `phoneAsUsername` 后也可填已验证手机号。
2. 主题需提交 `areaCode`、`phoneNumber`、`smsCode` 及对应的 `loginType`。
3. 通过绑定流程（Bind flow）绑定为浏览器流程（Browser flow），或在客户端（Clients）> `<client-id>` > 高级（Advanced）> 认证流程覆盖（Authentication flow overrides）中指定浏览器流程（Browser Flow）。

**失败表现：** 未找到已验证号码用户、验证码缺失或不匹配时返回表单错误。被禁用或处于暴力破解临时锁定中的用户不能通过。`Phone Credit Login Form` 未收到 `loginType=phone` 时只记录尝试而不认证。缺少对应 FTL 模板会导致页面无法渲染。这两个认证器只服务于浏览器表单，不用于 token 端点。

**手机号作为账号（`phoneAsUsername`）：**
- `Phone Or Password Login Form` 提供执行器配置 `Allow phone number as username`（键 `phoneAsUsername`），**默认关闭**（无配置或缺少该键均视作关闭）。需要时在流程里给该执行器新建配置并启用。
- 开启后，密码分支先按 Keycloak 原逻辑查用户名或邮箱。两者都找不到账户时，再把输入解析为手机号，按唯一的已验证手机号找到账户并校验密码。**用户名与邮箱优先**：若输入恰好是另一个账户的用户名，登录的是那个账户而非号码主人（见[已知限制](#已知限制)）。
- 开启 realm 暴力破解检测后，用户名/邮箱与号码两条路径的密码失败计数汇总在同一个账户上（空密码与锁定期间不计，登录成功后清零）。账户一旦锁定，锁定期间短信验证码登录也会被拒：`Phone Or Password Login Form` 的短信分支与 `Phone Credit Login Form` 登录前都会检查锁定状态，暂时锁定按临时禁用处理，永久锁定按账户禁用处理。
- 禁用账户、记住我等登录行为，以及事件记录和错误文案均沿用 Keycloak。号码找不到账户时的提示与未知用户名一致。登录页和忘记密码页只回显用户输入的号码，不暴露号码主人的用户名。
- 直授流程不读该开关，如需直授支持号码 + 密码，把直授流程的 `Username Validation` 换成 `direct-grant-validate-username-phone`（见下节）。

**号码写法：** 去掉首尾空白后，全数字按默认区号（`defaultAreacode`，默认 86）解析，或者以 `+` 开头写成 `+<区号> <号码>` / `+<区号>-<号码>`（区号与号码之间恰好一个空格或连字符）。邮箱、字母、多个分隔符、`86 138…` 这类不带 `+` 的写法都不按号码解析。解析结果还须通过号码校验，`areaLocked` 为真时只接受默认区号。通过号码找到账户后，插件会再用该账户的用户名回查确认指向同一账户。若回查命中别的账户（例如用户名恰好是另一账户的邮箱）或匹配到多个账户，则放弃号码登录并在日志打 WARN（只记号码尾号与账户 ID）。关闭 `phoneAsUsername` 后恢复只认用户名和邮箱。

**通行密钥（passkey）：**
- `Phone Or Password Login Form`（自 2.5.0 起）与原生 `Username Password Form` 一样支持通行密钥的 conditional UI。`Phone Credit Login Form` 不支持通行密钥。
- 在身份验证（Authentication）> 策略（Policies）> Webauthn Passwordless Policy 中启用 passkeys 后，登录页首次渲染、密码错误重绘与短信分支出错重绘都会带上通行密钥数据。浏览器自动填充或“使用通行密钥”按钮提交的凭据交给 Keycloak 原生通行密钥认证器校验，失败计数与原生一致。关闭 passkeys 时各登录分支不受影响。
- 主题必须渲染 Keycloak 的 conditional UI 标记（`enableWebAuthnConditionalUI` 为真时的隐藏表单 `#webauth`、用户名框 `autocomplete="username webauthn"` 与配套脚本），否则页面看不到入口。如需用户在账户中心注册通行密钥，还需在必需操作（Required actions）里启用 `Webauthn Register Passwordless`。请先接好登录页再启用，避免用户注册后无法登录。

**重新登录时锁定用户：**
- 当流程前一步已确定用户时（例如客户端带 `prompt=login` 或 `max_age` 要求重新登录，`Cookie` 认证器把 SSO 用户放进认证会话），两个表单都会锁定该用户（`Phone Or Password Login Form` 自 2.5.0 起，`Phone Credit Login Form` 自 2.6.0 起，详见 [CHANGELOG](./CHANGELOG.md)）。
- 锁定时登录页带上 `usernameHidden` 与 `registrationDisabled`（隐藏注册入口）。密码与通行密钥分支只认该用户，输错密码也不会解除锁定，自定义主题在 `usernameHidden` 为真时不必提交用户名。
- 短信分支同样只接受该用户本人的号码。其他号码不校验也不消费验证码，直接拒绝，页面提示与本人号码缺验证码或验证码错误时一致（2.6.0 起统一提示，见 [CHANGELOG](./CHANGELOG.md)）。
- 从忘记密码页返回登录页时，不按忘记密码页选中的用户锁定。`login-with-phone.ftl` 在 `usernameHidden` 为真时应隐藏注册入口与“记住我”，号码框仍由用户填写。

**记住我：** 两个表单的短信登录（自 2.6.0 起）与 Keycloak 原生表单保持一致：只有 realm 在 realm 设置（Realm settings）> 登录（Login）> 记住我（Remember me）开启该功能时，`rememberMe=on` 才生效；重新登录且前一步已确定用户时，不覆盖前一步留下的设置。

**暴力破解检测的部署建议：**
- `Phone Or Password Login Form` 会对错误密码计数。知道他人用户名、邮箱或（开启 `phoneAsUsername` 时）已验证号码的人，可能借此故意输错密码锁住对方，锁定期间对方连短信验证码也无法登录。
- 开启暴力破解检测时，在 realm 设置（Realm settings）> 安全防御（Security defenses）> 暴力破解检测（Brute force detection）把暴力破解模式（Brute Force Mode）设为暂时锁定（Lockout temporarily），不要选永久锁定（Lockout permanently）或先暂时后永久锁定（Lockout permanently after temporary lockout）。永久锁定会禁用账户，必须等管理员手动启用，用户无法自助恢复。
- 同时在反向代理或网关上按来源 IP 对登录表单提交（`/realms/<realm>/login-actions/authenticate`）限流。若直授流程启用了 `direct-grant-validate-username-phone`，对 token 端点（`/realms/<realm>/protocol/openid-connect/token`）也要同样限流。

### 直授手机号登录

**前置条件：**
- 在客户端（Clients）> `<client-id>` > 设置（Settings）> 能力配置（Capability config）开启直接访问授权（Direct access grants）。
- 用户已有已验证手机号，且没有未完成的必需操作。
- 验证码从 `/sms/authentication-code` 获取。

**步骤：**
1. 复制 `direct grant`，删除或禁用副本中原有的用户名、密码等不需要的执行器。
2. 依次添加 `Provide phone number`（`phone-number-authenticator`）与 `Provide verification code`（`verification-code-authenticator`），均设为必需（Required）。
3. 通过绑定流程（Bind flow）绑定为直接授权流程（Direct grant flow），或在客户端（Clients）> `<client-id>` > 高级（Advanced）> 认证流程覆盖（Authentication flow overrides）中指定直接授权流程（Direct Grant Flow）。
4. 向 OIDC token 端点发送 form 参数 `grant_type=password`、`client_id`、`areaCode`、`phoneNumber`、`smsCode`，机密客户端另带客户端认证。

**失败表现：** 手机号、用户或验证码校验不通过时，认证器返回 OAuth `invalid_grant`（不返回短信 REST 的 `ApiError`）。验证码按 `OTP` 校验并在成功后消费。未启用直授、未绑定正确流程或用户尚有必需操作时，同样拿不到 token。界面上显示的 `Verification Code Max Age` 不会被当前校验逻辑读取，有效期以发码配置与落库记录为准。

**用户名 / 邮箱 / 手机号 + 密码：** 复制内置 `direct grant`，将 `Username Validation`（`direct-grant-validate-username`）替换为 `Username, Email or Phone Validation`（`direct-grant-validate-username-phone`），保留原有密码执行器并按上述方式绑定。账号仍通过 `username` 参数提交，优先查用户名或邮箱，均未命中时再按唯一的已验证手机号查找。号码写成纯数字（按默认区号）或 `+<区号> <号码>` / `+<区号>-<号码>`。查不到账户时响应与未知用户名一致（`invalid_grant`）。号码命中的账户同样要满足上节的用户名回查规则，暴力破解计数由 Keycloak 自带密码执行器负责。

### Everybody 自动开户

**前置条件：** 允许通过手机号验证直接创建新账户，客户端已开启直接访问授权（Direct access grants）。因为直授无法交互补填资料，需提前按业务调整 User Profile 必填规则和默认必需操作。

**步骤：**
1. 复制 `direct grant`，只保留必需（Required）的 `Authentication everybody by phone`（`everybody-phone-authenticator`），按上节方式绑定为 realm 或客户端直授流程。
2. 新号码先请求 `/sms/authentication-code`，再提交 `areaCode`、`phoneNumber`、`smsCode` 换取 token。
3. 只有当 realm 的顶层流程树中存在启用的 Everybody 执行器、且所在父流程未禁用时，发码端点才允许未注册号码取码。该门控只检查流程是否存在，不检查当前客户端最终绑定了哪条流程。
4. 验证码通过后，若找不到已验证号码用户，插件会以号码部分作为用户名创建并启用账户，再写入已验证手机号。

**失败表现：** 未启用该执行器时，`authentication-code` 对未注册号码返回 `USER_NOT_FOUND`（`login-code`、`reset-code` 同样返回该码，`registration-code` 与 `verification-code` 不会）。号码部分已被其他账户占作用户名时会拒绝开户。新用户缺少 User Profile 必填项或有未完成必需操作时，直授会被 Keycloak 拒绝，短信验证通过并不保证必然换回 token。人机验证、重发冷却与小时记录限制依然生效，准确边界见 [API.md](./API.md#频控与验证码生命周期)。

### 注册

**前置条件：**
- 在 realm 设置（Realm settings）> 登录（Login）启用用户注册（User registration），并部署支持注册字段的主题。
- 号码由插件在注册成功阶段直接写入用户属性，不经过 User Profile，因此不需要给 `phoneNumber` 开用户编辑权限。如需在后台展示，按[User Profile 属性声明](#user-profile-属性声明)配置。
- 使用手机号创建动作（`registration-phone-username-creation`）时，主题必须以 `username=<号码>` 提交用户名，否则返回 400。仅手机号注册还需调整姓名、邮箱等必填规则，仅隐藏页面字段不会取消后端校验。

**步骤：**
1. 复制 `registration`，在注册表单子流程内按下表选配动作，新增项均设为必需（Required）。
2. 保留且只使用一个用户创建动作，并把创建动作放在验证动作之前。仅手机号方案用手机号创建动作替换 `Registration User Creation`，手机号/邮箱二选一方案保留原生 `Registration User Creation`。
3. 通过绑定流程（Bind flow）绑定为注册流程（Registration flow）。

| 显示名 | ID | 用法 |
| --- | --- | --- |
| `Phone Validation` | `registration-phone` | 必须填写手机号与 `/sms/registration-code` 获取的 `smsCode` |
| `Phone Or Email Validation` | `registration-phone-or-email` | 与上一项按方案二选一。主题提交 `credentialType=phone` 或 `email`，手机号分支校验注册验证码，邮箱分支校验邮箱与密码 |
| `Registration Phone As Username Creation` | `registration-phone-username-creation` | 仅手机号方案。替换原生用户创建并移到最前，不要启用“邮箱作为用户名”，也不要用于邮箱注册分支 |
| `Registration Least` | `registration-least` | 给主题设置 `registrationLeast=true` 以简化页面，不能代替 User Profile 校验 |
| `Redirect parameter reader` | `registration-redirect-parameter` | 从实际 `redirect_uri` 的查询参数写用户属性，不读取任意登录 URL 参数。配置标签为 `Accept query param`（内部键 `registration.parameter.accept`），多个允许名称用 `##` 分隔。生产必须显式列出允许名称，禁止包含敏感账户属性 |

**失败表现：** 号码已被占用、验证码无效，或未满足 User Profile 必填项时，注册不会完成。验证码在表单 `validate` 阶段只做校验，在 `success` 阶段才消费，其他字段报错时无需重新发码。需要无密码注册时可停用副本中的 `Password Validation`，但必须同步调整主题与 User Profile 规则，且邮箱分支自身仍要求密码。参数读取器只写用户属性，不会放宽客户端允许的重定向 URI 检查。

### 重置凭据

Keycloak 26.8.3 起，清除已选用户会重启整个认证流程。升级到 26.8.4 时请同步升级插件，尤其是启用了 `phoneAsUsername` 的环境。两种手机号登录表单从“忘记密码”返回时会重新开始登录，不沿用忘记密码时选中的用户。若已有有效 SSO 会话或操作令牌指定了用户，忘记密码流程会沿用该用户并跳过选人页面。

**前置条件：** 在 realm 设置（Realm settings）> 登录（Login）开启忘记密码（Forgot password），主题提供 `login-reset-password-with-phone.ftl`。短信分支要求用户有已验证号码；保留邮箱分支时需配好 realm 邮件服务。

**步骤：**
1. 复制 `reset credentials`。
2. 把 `Choose User` 替换为必需（Required）的 `Reset Credential With Phone`（`reset-credentials-with-phone`）。
3. 把 `Send Reset Email` 替换为 `Send Reset Email If Not Phone`（`reset-credential-email-with-phone`），并**将该项设为条件（Conditional）**。
4. 保留后续的 `Reset Password` 等步骤，通过绑定流程（Bind flow）绑定为重置凭据流程（Reset credentials flow）。

手机号分支不提交能命中账户的 `username`，而是提交 `areaCode`、`phoneNumber` 和 `/sms/reset-code` 获取的 `smsCode`，校验通过后会写入跳过邮件标记。用户名/邮箱分支仍经邮件验证后进入密码重置。

**失败表现：** 手机号未找到用户或 `RESET` 验证码不通过时停留在重置表单。`Send Reset Email If Not Phone` 设为必需（Required）会无条件走邮件验证，设为替代（Alternative）则会直接跳过邮件验证，两者都不符合条件分支预期。不要直接删除邮件验证却仍保留只输用户名的分支。

### 必需操作一览

**前置条件：** 已部署核心模块和相应主题。在身份验证（Authentication）> 必需操作（Required actions）中注册并启用实际需要的操作，不要一律勾选为所有用户的默认操作。

**步骤：** 按下表按需启用。未配置短信凭据时由 MFA 认证器自动下发 `CONFIGURE_SMS_OTP`，无需把它加到所有用户。号码验证与解绑的 REST 细节见 [API.md](./API.md#绑定与解绑手机号)。

| ID | 显示名 | 作用 |
| --- | --- | --- |
| `CONFIGURE_SMS_OTP` | `Configure OTP over SMS` | 校验 `VERIFY` 验证码并创建短信 OTP 凭据。首次绑定与已有已验证号码保护见[浏览器短信 MFA](#浏览器短信-mfa) |
| `UPDATE_PHONE_NUMBER` | `Update Phone Number` | 显示资料更新页面，当前操作自身不验证新号码，且要求提交号码与现值一致。真正绑定或改号通过 `/sms/update-profile` 完成。**该接口（自 2.3.0 起）只认白名单客户端签发的 Bearer 令牌**，登录主题页拿不到这种令牌，无法再在此页面用 Cookie 改号，请引导用户前往账户中心操作 |
| `VERIFY_PHONE_OR_EMAIL` | `Verify Phone or Email` | 邮箱与手机号均未验证时触发验证。只有非空号码且 `phoneNumberVerified=true` 才算手机已验证，否则进入继承的邮箱验证流程 |

**失败表现：** 必需操作未启用或主题不匹配时，认证可能中断。仅有 `phoneNumber` 但 `phoneNumberVerified=false` 不算手机已验证。直授客户端无法完成需要页面交互的必需操作。

## API 概览

所有路径均相对 `<base-url>/realms/<realm>`，其中 `<base-url>` 包含部署时配置的相对路径。以下示例中的 `<base-url>`、`<realm>`、`<client-id>`、`<client-secret>`、`<短信验证码>` 以及示例手机号 `13800000000` 在实际调用时都必须替换。

| 方法 | 路径 | 用途 | 认证要求 |
| --- | --- | --- | --- |
| GET | `/sms` | 短信配置与区号列表 | 无 |
| POST | `/sms/registration-code` | 注册验证码 | 人机验证（未提交或未通过时，可凭已启用的机密客户端 `client_id` + `client_secret` 放行） |
| POST | `/sms/authentication-code` | 直授与短信认证验证码 | 同上；未注册号码受 Everybody 门控 |
| POST | `/sms/login-code` | 浏览器手机号登录验证码 | 同上；需已验证号码用户 |
| POST | `/sms/reset-code` | 重置凭据验证码 | 同上；需已验证号码用户 |
| POST | `/sms/verification-code` | 绑定或首次配置 MFA 验证码 | 人机验证（未提交或未通过时，可凭已启用的机密客户端 `client_id` + `client_secret` 放行） |
| GET、POST | `/sms/<发送端点>/resend-expires` | 五个发送端点各自的重发冷却查询 | 无 |
| POST | `/sms/update-profile` | 验证并绑定手机号 | 用户 Bearer 访问令牌，签发客户端须在 `allowed-write-clients` 内（默认 `account-console`）。不认 Identity Cookie（防 CSRF） |
| POST | `/sms/update-profile/unset` | 解绑号码与短信 OTP 凭据 | 同上，另需开启 `allow-unset` 且用户邮箱已验证 |
| GET、POST、OPTIONS | `/geetest/code` | 极验配置与预检 | 不强制登录 |
| GET、POST、OPTIONS | `/tencent/code` | 腾讯云配置与预检 | 不强制登录 |
| GET、OPTIONS | `/recaptcha/code` | reCAPTCHA 配置与预检，无 POST | 不强制登录，不返回 siteKey |
| POST | `/protocol/openid-connect/token` | 手机号直授换 token | 客户端认证与已绑定的直授流程 |

### 示例一：发送登录 / 认证验证码

以下是**可信后端**凭机密客户端密钥获取 `OTP` 验证码的完整示例；前端直接发码时不得携带 `client_secret`，应提交对应服务商的人机验证参数。浏览器登录表单应调用 `/sms/login-code`，不要混用验证码类型。

```bash
curl -X POST '<base-url>/realms/<realm>/sms/authentication-code' \
  --data-urlencode 'areaCode=86' \
  --data-urlencode 'phoneNumber=13800000000' \
  --data-urlencode 'client_id=<client-id>' \
  --data-urlencode 'client_secret=<client-secret>'
```

成功返回 HTTP 200。两个字段均为 epoch 毫秒时间戳，不是剩余秒数：

```json
{"expiresIn":1793097300000,"resendExpires":1793097060000}
```

### 示例二：直授换取 token

客户端启用直授并绑定前述手机号流程后，提交刚获取的 `OTP` 验证码换取令牌。公共客户端省略 `client_secret`。

```bash
curl -X POST '<base-url>/realms/<realm>/protocol/openid-connect/token' \
  --data-urlencode 'grant_type=password' \
  --data-urlencode 'client_id=<client-id>' \
  --data-urlencode 'client_secret=<client-secret>' \
  --data-urlencode 'areaCode=86' \
  --data-urlencode 'phoneNumber=13800000000' \
  --data-urlencode 'smsCode=<短信验证码>'
```

成功返回 HTTP 200 和 Keycloak 标准令牌对象。以下仅展示访问令牌字段：

```json
{"access_token":"<Keycloak签发的访问令牌>"}
```

其余端点的完整参数与旧字段兼容范围、响应与错误码，以及人机验证字段、CORS 和前端迁移，统一在 [API.md](./API.md) 维护。

## 生产环境检查清单

| 检查项 | 验收条件 / 风险 |
| --- | --- |
| 真实发送商 | 显式配置 `sender-service=aliyun` 并部署对应 jar，配齐模板、签名与短信权限后实测真发通过。不依赖默认 `dummy`，不假定配置错误会自动回退 |
| 不部署 dummy | `providers/` 中不含 `keycloak-sms-provider-dummy.jar`，避免验证码进入 info 日志 |
| 人机验证选型 | 安装并确认实际生效的实现。腾讯四个必填键、极验 ID/密钥、reCAPTCHA `secret` 与 `allowed-hostnames` 全部配齐，缺项一律拒绝。多模块并存时用 `spi-captcha-service--provider` 指定其一并重新 `kc.sh build`。未部署任何模块时会跳过人机验证 |
| 故障放行策略 | 腾讯 `allow-disaster-ticket`、`fallback-on-error` 与极验 `fallback_on_error`（v3、v4 共用）默认均不放行。开启任一项都意味着故障或伪造票据时跳过人机验证，只在已有短信侧频控时按需开启 |
| 客户端密钥 | 已启用的机密客户端凭正确 `client_id` + `client_secret` 可绕过失败的人机验证，secret 只能保存在可信后端。**已有登录 Cookie 不会自动豁免人机验证** |
| 反向代理与真实 IP | 短信频控与人机验证只取 Keycloak 连接的 `remoteAddr`。按 [代理指南](https://www.keycloak.org/server/reverseproxy) 配好 `proxy-headers` 和 `proxy-trusted-addresses`，只信任直连反代。反代须只认上游可信 CDN 节点的真实 IP 并覆盖外来转发头，上线前验证不同来源不会被算作同一个代理 IP |
| 区号文件 | `areacode.json` 已放到配置路径且进程可读，JSON 内容有效，`GET /sms` 返回许可列表 |
| 主题与资料 | `phone` 已单独部署，补齐 `smsOtpPhoneNumberMismatch` 文案，必填字段与各流程一致 |
| User Profile | 若声明 `phoneNumber` / `phoneNumberVerified`，两者仅开放管理员编辑，未托管属性策略不设为启用，不加格式校验器（见[User Profile 属性声明](#user-profile-属性声明)）。一旦用户可编辑这两个属性，Keycloak 自带的 Account REST（任意客户端、令牌带 `manage-account` 即可调）就能绕开插件的客户端白名单直接改号并保持已验证 |
| 写接口白名单客户端 | `allowed-write-clients` 里的客户端不要开启密码直授（Direct access grants）：默认直授流程不含插件的短信 MFA，只凭密码就能拿到可换绑、解绑号码的令牌。启用了旧版 token-exchange 时，不要授予交换到白名单客户端的权限，否则交换出的令牌 `azp` 会落入白名单 |
| 换绑解绑与短信 MFA | 当前换绑、解绑不要求二次验证，持白名单客户端有效令牌即可把号码换走或解绑，从而移走或删除短信第二因子（解绑另要求邮箱已验证）。评估令牌泄露风险时需计入这一点，近期认证或旧号码验证计划在后续版本加入 |
| 数据库迁移 | 验证码表为 `PHONE_MESSAGE_TOKEN_CODE`。`ATTEMPTS` 列由 Liquibase `token-code-attempts` 自动迁移并自带存在性前置检查，无需手工加列。上线按常规数据库变更流程做好备份并观察启动日志 |
| 短信防滥用 | 五类发码和 MFA 自动发送共享来源额度。结合共享出口与可信后端的正常流量调整 IP 上限和窗口，多节点部署须共享 Keycloak 一次性对象缓存。号码冷却、小时记录与来源额度的区别见 [API.md](./API.md#频控与验证码生命周期) |

## 开发

### 构建与验证命令

| 目的 | 命令 | 说明 |
| --- | --- | --- |
| 构建 provider | `mvn -B clean package` | 在仓库根目录运行，汇总产物位于 `target/providers/` |
| 单元测试 | `mvn -B test` | 默认模块测试，不启动集成测试模块 |
| 集成测试 | `mvn -B -Pit verify` | 需要可用 Docker。`it` profile 才加入集成测试模块，使用真实 Keycloak 容器 |

集成测试分两个套件：
- `PhoneProviderIT`：覆盖 provider/SPI/JPA/Liquibase 启动加载和短信配置接口，并验证 `dummy` 发码落库与重发冷却查询。
- `SecurityFixesIT`：
  - **短信 MFA 与 Cookie**：伪造及跨用户短信 Cookie 不可豁免、本人签名 Cookie 可用，首次 MFA 允许绑定新号码并禁止替换已有已验证号码。
  - **登录、通行密钥与重置凭据**：覆盖 `phoneAsUsername` 与用户名优先规则、暴力破解计数与锁定、通行密钥 conditional UI、重新登录锁定用户、短信登录“记住我”以及忘记密码流程回归。
  - **验证码、频控与号码校验**：Everybody 验证码不可重放、输错 5 次作废全部未过期验证码并保留冷却、注册其他字段错误不提前消费验证码，并发猜测不能绕过 5 次上限，并发发送遵守冷却，以及同会话/IP 频控与号码规范化。
  - **绑定接口鉴权**：拒绝只带 Identity Cookie 的跨站请求、接受白名单客户端签发的 Bearer 令牌，并拒绝白名单外客户端的令牌。

集成测试使用隔离的 `dummy` 发送商与 `phone-it` 主题，不能替代生产发送商和前端主题验收，也没有证明严格的小时配额。

### 发版约定

发布时同步各模块版本与 CHANGELOG，完成构建和验证后，为发布提交创建附注标签 `vX.Y.Z`，将提交和标签推送到 `github`、`码云`，并在 GitHub Release 附上本次构建的 provider jar。以下为发布人员操作示意，不是部署步骤：

```bash
git tag -a vX.Y.Z -m 'vX.Y.Z: <本次变更说明>'
git push github <发布分支> vX.Y.Z
git push 码云 <发布分支> vX.Y.Z
```

Release 附件取 `target/providers/` 的六个 provider jar，并标清可选模块与 `dummy` 的测试用途。集成测试模块不作为 provider 发布。

## 版本与升级

当前版本为 **2.6.0**，Keycloak 基线为 **26.8.4**。版本历史见 [CHANGELOG.md](./CHANGELOG.md)，接口和安全迁移见 [API.md](./API.md#前端迁移步骤)。

### 已知限制

| 项目 | 说明 |
| --- | --- |
| 小时发送上限 | 不是严格的“每号码每类型每小时最多 3 次”硬配额，验证成功也会清空计数。准确边界见 [API.md](./API.md#频控与验证码生命周期) |
| 跨来源前端与 reCAPTCHA | 跨域部署需在真实代理与浏览器 Cookie 策略下验收 CORS。reCAPTCHA 的 siteKey 需由前端自行提供 |
| 配置键命名 | 阿里云动态键与极验 `fallback_on_error` 保留原始写法，暂无 kebab-case 别名，见[配置命名例外](#配置命名例外) |
| 手机号作为账号 | 用户名和邮箱优先于号码。若有人把自己的用户名设成别人的已验证号码，号码主人无法再用“号码 + 密码”登录，只能改用用户名、邮箱或短信验证码。这属于拒绝服务影响，不会登进号码主人的账户 |

## 致谢

感谢上游作者及 [keycloak-sms-provider](https://github.com/mths0x5f/keycloak-sms-provider)、[keycloak-phone-authenticator](https://github.com/FX-HAO/keycloak-phone-authenticator) 项目的代码与实现参考。
