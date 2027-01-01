# 变更记录

部署与认证流程配置见 [README.md](./README.md)，接口契约、安全行为与前端迁移步骤见 [API.md](./API.md)。本文只记录版本变化，不替代部署或接口参考。

当前版本为 **2.6.0**，Keycloak 基线为 **26.8.4**。早期版本不补写未经确认的发布日期。

## 2.6.0（2027-01-01）

| 类别 | 变更 |
|---|---|
| 兼容 | 编译与集成测试基线升到 Keycloak 26.8.4。修复 26.8.3 起启用 `phoneAsUsername` 后正确密码被退回登录页、错误密码无提示且不计入暴力破解的问题。 |
| 修复 | 两种手机号表单从「忘记密码」返回时重新开始登录。重置凭据时沿用 Keycloak 已选定的用户。若选定的账户已失效，不校验其他账户的短信验证码。重置表单输入错误不再增加上次登录账户的密码失败次数。 |
| 安全 | reCAPTCHA 校验页面主机名和 v3 分数。使用该模块的部署升级前须配置 `spi-captcha-service-recaptcha-allowed-hostnames`，否则人机验证一律不通过；v3 可用 `spi-captcha-service-recaptcha-min-score` 设置阈值，详见 [README](./README.md#recaptcha)。 |
| 安全 | `Phone Credit Login Form`（纯短信登录表单）认流程前一步已确定的用户（如 `prompt=login` / `max_age` 重新登录时 `Cookie` 认证器放入的 SSO 用户），做法与 2.5.0 的 `Phone Or Password Login Form` 一致：设 `USER_SET_BEFORE_USERNAME_PASSWORD_AUTH`，登录页带 `usernameHidden`、`registrationDisabled`，出错重绘后保持锁定；只接受该用户本人的号码，锁定用户已不可用时按 `userNotExists` 拒绝；其他号码不校验验证码就拒绝，不消费验证码，页面提示与本人号码缺验证码（`requireSmsCode`）或验证码错误（`smsCodeMismatch`）时相同，事件记 `different_user_authenticating` 并只留号码尾号。从「忘记密码」返回登录页时清掉忘记密码页选中的用户，不按他锁定。以前本表单照样按提交的号码找人，其他账户的号码加该号码收到的有效验证码会校验通过并消费掉验证码，只靠 Keycloak 最后的 `DIFFERENT_USER_AUTHENTICATED` 检查拦住。前一步没有确定用户的首次登录不变；流程里本表单之前已有确定用户的步骤（如 `Username Form`）时，本表单现在只接受该用户的号码。`Phone Or Password Login Form` 的短信分支同样改为这样提示，2.5.0 对其他号码提示 `userNotExists`：前一步凭用户输入确定用户时，不用发短信就能从提示差异确认号码是否属于该用户名。 |
| 安全 | 短信登录（`Phone Credit Login Form` 与 `Phone Or Password Login Form` 的短信分支）的「记住我」改用 Keycloak 的 `AuthenticatorUtils.processRememberMe`，与原生 `Username Password Form` 一致：realm 关闭「记住我」时表单带 `rememberMe=on` 也不生效；前一步已确定用户时（重新登录）不改前一步留下的设置。以前只看表单字段：realm 关闭「记住我」时提交 `rememberMe=on` 仍会建出 remember-me 会话并下发记住用户名的 Cookie（Keycloak 把这类会话视为无效，SSO 与刷新令牌随之失效）；重新登录时还会用表单值覆盖前一步的设置。realm 开启「记住我」时的首次登录不变。 |
| 安全 | 短信发送增加会话与客户端 IP 频控，默认每 300 秒每会话 5 次、每 IP 20 次，换号码和用途仍共用额度。部署前核对可信代理和共享出口流量，详见 [配置参考](./README.md#核心phone-provider-config)。 |

## 2.5.0 — 2026-12-11

| 类别 | 变更 |
|---|---|
| 功能 | `Phone Or Password Login Form` 支持通行密钥（passkey）登录，行为与 Keycloak 自带的 `Username Password Form` 一致：realm 开启 passkeys 后，登录页首次渲染、密码错误重绘与短信分支出错重绘都带上 conditional UI 数据，通行密钥提交交给 Keycloak 的 `WebAuthnConditionalUIAuthenticator` 校验与计数。从「忘记密码」返回登录页时清掉忘记密码页选中的用户，登录页不会带出该用户的通行密钥信息。passkeys 关闭时行为不变。主题须渲染 conditional UI 部分才看得到入口，见 [README](./README.md#浏览器手机号登录表单)。`PhoneOrPasswordLoginFormFactory.create` 改为按会话新建认证器，公共常量 `SINGLETON` 保留但标为废弃，不再由 `create` 返回。 |
| 安全 | `Phone Or Password Login Form` 认流程前一步已确定的用户（如 `prompt=login` / `max_age` 重新登录时 `Cookie` 认证器放入的 SSO 用户），与原生表单一致：设 `USER_SET_BEFORE_USERNAME_PASSWORD_AUTH`，登录页隐藏用户名、不显示注册入口，出错重绘后保持锁定；密码、号码 + 密码与通行密钥只认该用户；短信分支只接受该用户本人的号码，其他号码（或锁定用户已不可用时）在校验验证码之前按 `userNotExists` 拒绝，不消费验证码，事件记 `different_user_authenticating` 并只留号码尾号。以前输错一次密码后表单就接受其他账户的凭据，只靠 Keycloak 最后的 `DIFFERENT_USER_AUTHENTICATED` 检查拦住。 |
| 修复 | `UPDATE_PHONE_NUMBER` 必需操作提交时，表单不带 `phoneNumber`（User Profile 把号码设为只读或不在资料表单中）不再空指针返回 500，用户已有号码时视为未尝试改号直接通过；提交的号码与现值比较前去掉首尾空白。用户没有号码、号码不同或试图清空已有号码时照旧拒绝，错误消息不变。 |
| 文档 | README 补充配套前端的 GitHub 地址、版本对应与主题 jar 安装步骤；API.md 错误码全表的项数更正为 21。 |

## 2.4.1 — 2026-12-09

| 类别 | 变更 |
|---|---|
| 修复 | 表单提交缺区号时按默认区号补上：注册（三个表单动作）、手机号登录表单、重置凭据、短信 MFA 首次配置、手机号直授以及 form 格式的发码请求，`areaCode`（`area_code`）缺失或去掉首尾空白后为空时，先取旧字段 `area_code`，仍为空再用 `spi-phone-provider-config-default-areacode` 补上，然后按原规则校验与规范化。以前缺区号一律当作没填手机号拒绝（表单提示「请填写手机号码」、发码返回 `PHONE_NUMBER_REQUIRED`）：前端区号下拉框没有选项或被禁用时浏览器不提交该字段，用户填了号码仍无法注册。区号有值但不合格时不替换，照旧拒绝；JSON 请求与重发查询不补，仍须带区号。 |

## 2.4.0 — 2026-12-02

| 类别 | 变更 |
|---|---|
| 功能 | 密码登录支持「手机号 + 密码」：`Phone Or Password Login Form` 新增执行器配置 `phoneAsUsername`（`Allow phone number as username`），**默认关闭**，没有执行器配置或缺少该键都按关闭处理，升级后已有部署行为不变；需要时给 `auth-phone-password-login-form` 执行器新建配置并打开。开启后用户名 / 邮箱都找不到账户时，按唯一的已验证手机号查找账户并直接对它校验密码；直授新增 `direct-grant-validate-username-phone`，复制 `direct grant` 流程并把 `Username Validation` 换成它即可使用。查找顺序固定为用户名 / 邮箱优先；号码找到的账户，其用户名按用户名 / 邮箱查找须查回它自己，否则不按号码登录并打 WARN。号码路径的 `ATTEMPTED_USERNAME` 始终是用户输入，登录页与忘记密码页不会出现号码主人的用户名。 |
| 安全 | 修复 `Phone Or Password Login Form` 在 Keycloak 26.8.2 上暴力破解计数从不生效：Keycloak 只把类别为 `password`、`otp`、`recovery-authn-codes` 的认证器失败计入暴力破解，本表单的类别原为 `phone`，用户名 + 错误密码一直不计数，锁定阈值形同虚设。现在 realm 开启暴力破解检测后，本表单的错误密码（用户名 / 邮箱与号码两条路径）计入对应账户，空密码与锁定期间的尝试不计；整个登录流程成功后计数清零，与 Keycloak 自带的用户名密码表单一致。短信验证码分支的计数方式不变，但它登录前会检查锁定：用户名 / 邮箱（开启 `phoneAsUsername` 后还有号码）输错密码达到阈值把账户锁定后，锁定期间该账户的短信验证码登录（本表单短信分支与 `Phone Credit Login Form`）也会被拒绝；以前本表单输错密码不计数，不会因此拦住短信登录。部署建议（只用暂时锁定、在登录表单前限流）见 [README](./README.md#浏览器手机号登录表单)。 |
| 安全（行为变更） | `auth-phone-password-login-form` 的 reference category 由 `phone` 改为 `password`，密码分支登录成功时按 Keycloak 原生方式登记本次使用了 `password` 凭据。认证器选择与「换一种方式」不读这两个值，不受影响。会变化的地方：配置了 `Conditional - Level Of Authentication` 的流程，`password` 会归到本表单所在的级别，`kc_action=UPDATE_PASSWORD` 与删除密码凭据按该级别要求认证；`Condition - credential` 能识别出本次用了密码；账户控制台按流程中出现的类别决定显示哪些凭据类型，realm 自带流程已含 `password`，通常没有变化。 |

## 2.3.0 — 2026-11-23

**升级前必读**：绑定、解绑接口只认白名单客户端（默认 `account-console`）签发的 Bearer 令牌；腾讯容灾票据与极验 v3 宕机放行默认关闭。调用方与配置需先按下表调整，详见 [API.md](./API.md#安全行为变更)。

| 类别 | 变更 |
|---|---|
| 安全（**破坏性**） | `/sms/update-profile` 与 `/sms/update-profile/unset` 只认 Bearer 访问令牌，不再接受 Keycloak Identity Cookie：该 Cookie 是 `SameSite=None`，以前任意站点可用跨站表单以登录用户身份换绑号码（并标记已验证）或解绑号码。只带 Cookie 返回 `401 AUTHENTICATION_REQUIRED`，且先于请求体解析检查。**调用方须改为携带用户访问令牌后再升级**。登录主题里靠 Cookie 调该接口的改号页（如 `UPDATE_PHONE_NUMBER` 必需操作页）随之无法改号，需改到账户中心完成；接口没有 CORS，只支持同源调用。 |
| 安全（**破坏性**） | 绑定、解绑接口还要求令牌的签发客户端（`azp`）在新配置 `spi-phone-provider-config-allowed-write-clients` 白名单内，默认只有 `account-console`，否则返回新错误码 `403 CLIENT_NOT_ALLOWED`（先于请求体解析）。只认 Bearer 时，同 realm 任意客户端为用户签的令牌都能换绑号码。没有改用 audience 或角色校验，因为默认配置下新建客户端的令牌同样带 `aud=account` 和 `manage-account`。用其他 clientId 调用的部署须先把该客户端加进白名单。写成 `,` 表示全部拒绝并在启动时打 ERROR。 |
| 安全 | 校验验证码前对该条记录加悲观写锁：以前并发提交错误验证码可绕过「输错 5 次作废」，现在任何并发交错下同一条验证码最多比对 5 次。不改表结构。 |
| 安全（行为变更） | 请求里的号码统一校验并规范化：区号允许前导 `+`，去掉前导 0 后为 1～3 位；号码为 5～15 位纯数字，区号加号码不超过 15 位，区号 86 时须为 `1` 开头的 11 位。以前逗号分隔的多号码会原样交给短信服务商群发，超长号码在短信发出后才因落库失败返回 500、不留频控记录，`086`、`+86`、带空白等写法各算一个号码绕过冷却和小时上限，号码里的换行还能伪造日志行。现在 REST 接口不合格返回 `400 PHONE_NUMBER_INVALID`（先于人机验证检查），表单与认证器复用 Keycloak 自带的 `error-invalid-value` 文案；原来能通过的 4 位区号被拒。已存号码的读取路径不变，但历史上以非规范写法存入的号码（如区号带前导 0）不再能被新请求匹配到。日志里的号码只打尾号 4 位；重发查询没有冷却记录时不再打 ERROR 和堆栈。 |
| 安全（**破坏性**） | 腾讯 `allow-disaster-ticket` 默认由 `true` 改为 `false`：`trerror_` / `terror_` 前缀票据任何人都能构造，以前默认放行等于没有人机验证。腾讯前端 SDK 加载失败时用户将发不了短信；需要容灾的部署显式开启，启动时会打 WARN。前端配置接口配置不完整时的消息改为「腾讯云验证码配置不完整」。 |
| 安全（**破坏性**） | 极验 v3（默认版本）的宕机模式改由 `fallback_on_error` 控制，默认关闭：以前 register 失败时无条件登记宕机 challenge，之后三个字段非空即放行。现在默认不登记，极验不可用时人机验证不通过；`fallback_on_error` 同时管 v3 和 v4，配置键不变。 |
| 安全 | 发送短信前按 realm、号码、用途在 Keycloak 一次性对象存储中原子占位：以前同号码并发发送可绕过重发冷却与小时上限。并发请求只有一个真正发出，其余返回 `RESEND_TOO_SOON`（占位方记录未提交时不带 `details.resendExpires`）；发送失败或事务回滚时立即释放占位，节点在发送途中宕机时该号码最多被锁 60 秒；发送成功后占位缩短到 5 秒，之后按数据库记录判断冷却，验证码被成功消费后可立即重发。 |
| 安全 | 短信 MFA 的发码与校验改用短信 OTP 凭据里登记的号码，不再读 `phoneNumber` 用户属性，属性被改动后第二因子不会跟着走。旧凭据没有号码数据时回退到属性并打 WARN。 |
| 安全 | 插件在每个 realm 首次使用时检查 User Profile：`phoneNumber` / `phoneNumberVerified` 对用户可编辑，或未托管属性策略为启用而 `phoneNumberVerified` 未声明时打一次 ERROR。推荐声明见 README「User Profile 属性声明」。 |
| 安全 | 同一号码有多个已验证账户时，按号码查找用户返回「用户不存在」并打 ERROR（只记账户 ID 与号码后 4 位），不再随机取一个；注册与 Everybody 自动开户把这种号码视为已占用，Everybody 返回 `USER_CONFLICT`，不建新账户。 |
| 安全（行为变更） | 极验 v4 `fallback_on_error` 默认由 `true` 改为 `false`；校验请求增加连接 3 秒、读取 5 秒超时；只有网络、超时类异常与极验 HTTP 5xx 在显式开启时放行，HTTP 4xx 与处理异常任何配置下都拒绝。以前 4xx 也会按默认值放行。 |
| 安全 | 腾讯容灾票据写日志时截断到前 16 个字符并替换换行等控制字符，防日志伪造；极验、腾讯的前端配置接口与校验使用同一套必填检查，空白也算缺失。「已部署人机验证但没有默认服务商」的 ERROR 每个进程只打一次，之后降为 DEBUG。 |
| 人机验证 | **行为变更**：部署了就必须生效。极验缺 `id` / `key`、腾讯缺四项必填键之一、reCAPTCHA 缺 `secret`（空白也算缺失）时不再放行，发送接口返回 `CAPTCHA_REQUIRED`，启动时打 ERROR；reCAPTCHA 缺 `secret` 时不再向 siteverify 发请求。部署多个人机验证模块但未用 `spi-captcha-service--provider` 指定默认时，发送接口拒绝并打 ERROR（以前跳过人机验证）。一个都不部署时仍跳过。受信机密客户端豁免不变。 |
| 重构 | 验证码校验、失败计数、号码绑定与注册表单两阶段校验收敛为单一实现；小时发送上限改为具名常量（仍为一小时 4 条）。外部行为不变。 |
| 扩展 SPI | `MessageSendResult` 新增 `Status` 枚举、`resendCooldown(...)`、`isResendCooldown()` 与错误码常量 `ERROR_CODE_*`；`int` 构造器标记 `@Deprecated`，`getStatus()` 仍返回原 int 值，自定义短信服务商实现无需修改，建议改用 `success()` / `failure(...)`。 |
| 重构 | 两个手机号登录表单共用逻辑抽到 `PhoneLoginFormSupport`（继承关系、模板与错误消息不变）。两个表单删除未使用的 `log` 字段；`challenge(…, MultivaluedMap)`、`makeForm`、`enabledUser(…, MultivaluedMap)`、`isTemporarilyDisabledByBruteForce` 标记 `@Deprecated(forRemoval = true)`，手机号分支已不调用，子类覆盖不再生效；用户属性名改用 `PhoneConstants` 常量；不再使用 `keycloak-services` 的 `ServicesLogger` 与 `Validation.isBlank`。外部行为不变。 |
| 依赖 | Keycloak 基线升至 26.8.2（安全补丁，无扩展 API 移除；自带 BouncyCastle 仍为 1.86）。 |
| 打包 | 腾讯云验证码 fat jar 不再捆绑 Keycloak 已提供的 Gson、commons-lang3、commons-io 和 commons-logging；阿里云短信 fat jar 不再捆绑 Gson、error_prone_annotations、httpclient、httpcore、commons-codec、commons-logging、commons-lang3 和 slf4j-api，运行时统一使用 Keycloak 提供的库。阿里云模块只使用默认 JSON 的 `CommonRequest` + `getCommonResponse`，不再捆绑 JAXB 运行时 `jaxb-runtime` 及其 txw2、istack、stax-ex 等传递依赖，避免与 Keycloak 自带版本发生同包冲突；仍保留 `javax.xml.bind`、`javax.activation` API。升级 `version.keycloak` 时需核对这些库。 |
| 包名 | 扩展模块分别改用独立包 `cc.coopersoft.keycloak.phone.providers.captcha.tencent`、`cc.coopersoft.keycloak.phone.providers.captcha.geetest`、`cc.coopersoft.keycloak.phone.providers.captcha.recaptcha`、`cc.coopersoft.keycloak.phone.providers.sender.aliyun`、`cc.coopersoft.keycloak.phone.providers.sender.dummy`，不再与核心模块或其他扩展共用包；provider ID 与配置不变，自定义代码若直接引用旧类全名需修改 import。 |

## 2.2.1 — 2026-10-27

| 类别 | 变更 |
|---|---|
| 首次配置短信 MFA | 必需操作 `CONFIGURE_SMS_OTP` 支持没有号码或号码尚未验证的用户绑定新号码：验证码通过后写入号码、标记已验证，再创建短信 OTP 凭据；同号码其他账户的验证状态会被取消。验证码通过 `/sms/verification-code` 获取。 |
| 已验证号码保护 | 已有已验证号码的用户只能使用原号码开启短信 MFA；提交其他号码返回 `smsOtpPhoneNumberMismatch`，不会修改号码或创建凭据。更换号码应走更新手机号流程，不能借首次配置 MFA 完成。 |
| 失败页面 | 缺少号码或验证码、验证码校验失败、号码不匹配时，仍渲染配置 MFA 页 `login-sms-otp-config.ftl`，不再错误渲染改号页 `login-update-phone-number.ftl`；回填 `areaCode`、`phoneNumber`。前端主题需提供 `smsOtpPhoneNumberMismatch` 文案。 |
| 验证码作废 | 输错 5 次时作废该号码该用途下所有未过期验证码，避免更早发出的验证码在最新一条作废后重新生效（2.2.0 引入的问题）；发送记录仍保留用于频控。 |
| 人机验证豁免 | 凭 `client_id` + `client_secret` 跳过人机验证只认已启用的机密客户端，禁用客户端与公共客户端不再适用。 |
| 回归测试 | `SecurityFixesIT` 新增首次绑定新号码与已有已验证号码不可更换的集成测试用例。 |
| 文档 | 重写 README 部署、配置与认证流程说明；将原迁移指南改名并扩充为 API.md 完整接口参考；新增本 CHANGELOG，集中维护历史与升级注意事项。 |

## 2.2.0

| 类别 | 变更 |
|---|---|
| 短信 MFA Cookie | 修复伪造 `SMS_OTP_ANSWERED` Cookie 可绕过短信第二因子的问题。Cookie 改为 Keycloak 签名令牌，绑定 realm、用户和短信 OTP 凭据。旧 Cookie 升级后失效，用户需重新完成一次短信验证。 |
| 验证码一次性消费 | 修复 Everybody 直授流程和手机号注册表单的验证码可重放、不累计失败次数的问题，各验证入口统一使用验证码服务。注册表单在校验阶段只检查，在成功阶段才消费，避免其他字段错误导致验证码提前失效。 |
| 频控 | 修复连续输错 5 次后删除发送记录、从而绕过重发冷却与小时配额的问题；现在只将当前验证码置为过期，保留用于频控的发送记录。 |
| 极验 v3 宕机状态 | 将进程级共享状态改为按 challenge 登记在 Keycloak 一次性对象存储中，仅本服务初始化失败时生成的 challenge 可进入宕机校验，避免一个用户初始化失败导致其他用户被放行。 |
| 号码验证状态 | `VERIFY_PHONE_OR_EMAIL` 根据非空号码及 `phoneNumberVerified=true` 判断号码已验证，不再仅判断号码属性存在。 |
| 短信服务商 | 显式配置的服务商未部署时拒绝发送，不再静默回退到其他实现或 `dummy`；服务商 ID 匹配仍不区分大小写。 |
| 腾讯云验证码协议 | `DescribeCaptchaResult` 固定发送协议必填的 `CaptchaType=9`；它不是滑块等验证码类型的枚举。旧 `spi-captcha-service-tencent-captcha-type` 配置不再控制请求，非 `9` 值只记录警告，纠正 2.1.0 的错误修改。 |
| 极验配置接口 | 极验 v3 初始化响应恢复前端所需的 `success`、`gt`、`challenge`、`new_captcha`，并保留统一配置字段；v4 响应结构不变。 |
| 阿里云短信 | 只有响应 `Code=OK` 才视为发送成功，其他业务错误和无效响应返回失败；发送国际号码时保留区号。 |
| Everybody 自动开户 | realm 中启用 `everybody-phone-authenticator` 且父流程未禁用时，`/sms/authentication-code` 允许未注册号码获取验证码，支持后续自动开户。 |
| 代码整理 | 删除未使用的 `PhoneNumber(JsonNode)` 构造器；验证码实体的 `equals`、`hashCode` 支持空 ID。 |
| 基线与依赖 | Keycloak 升级到 26.8.1，BouncyCastle 对齐到 1.86；升级腾讯云 SDK、Lombok、org.json 等依赖。阿里云模块继续由 Keycloak 提供 BouncyCastle，不在插件中重复捆绑。 |
| 回归测试 | 新增基于 Testcontainers 的 `SecurityFixesIT`，覆盖伪造及跨用户使用短信 OTP Cookie、Everybody 验证码重放、验证码作废后重发冷却仍生效，以及注册表单仅在成功时消费验证码等场景。 |

## 2.1.0

| 类别 | 变更 |
|---|---|
| Keycloak 基线 | 完成从 Keycloak 25.x 到 26.x 的升级，**2.1.0 发布标签的基线为 26.7.0**；26.6.4 只是升级过程中的中间版本，不是 2.1.0 的发布基线。 |
| 26.x 兼容与时间类型 | 延续并完善 26.x 兼容调整：使用 `AuthResult.user()`、`JsonNode.properties()`；持久层使用 `LocalDateTime`，移除 `@Temporal`，修复迁移后的时间戳及重发查询错误。部分调整已随 2.0.0 进入代码，不是全部首次引入于 2.1.0。 |
| 人机验证配置响应 | 清理 `CaptchaConfigResponse` 的历史 `success` 字段，统一使用 `captchaAppId` 等配置字段；极验 v3 初始化字段的兼容性随后在 2.2.0 恢复。 |
| 验证码泄露 | 移除业务发送及验证路径中将验证码明文写入 info 日志、Keycloak 事件详情的行为；测试专用 `dummy` 仍会输出验证码，不应部署到生产。 |
| 验证码防爆破 | 同一验证码累计校验失败达到 5 次即作废，必须重新发送。表 `PHONE_MESSAGE_TOKEN_CODE` 新增 `ATTEMPTS` 列，由 Liquibase 变更集 `token-code-attempts` 随插件启动迁移，无需手工加列。作废时误删发送历史的问题在 2.2.0 修复。 |
| 常量时间比较 | 验证码通过 `MessageDigest.isEqual` 比较，替代逐字符提前返回的字符串比较。 |
| REST 错误与频控 | 区分重发冷却 `RESEND_TOO_SOON`、小时发送超限 `SMS_SEND_LIMIT_EXCEEDED` 和归属地拦截 `ILLEGAL_PHONE_NUMBER`；重发冷却响应可携带 `details.resendExpires`。绑定号码时区分验证码不匹配与验证码流程失效。 |
| 腾讯云容灾票据 | 识别前端 `trerror_`、`terror_` 前缀容灾票据，增加 `spi-captcha-service-tencent-allow-disaster-ticket` 开关，默认放行；安全取舍详见 API.md。 |
| 凭据结构 | 使用凭据模型序列化 `credentialData`，修复手工拼接 JSON 导致遗漏 `areaCode` 或结构错误的问题。 |
| 腾讯云历史更正 | ~~修复腾讯云 `captchaType` 被硬编码 `9` 覆盖、配置项不生效的问题。~~ 该修改有误，**已在 2.2.0 更正**：协议要求 `CaptchaType` 固定为 `9`。 |
| 并发与健壮性 | 修复区号缓存、极验服务状态和 `JsonUtils` 的线程安全问题；验证码查询按创建时间选择最新记录，避免并发记录引发非唯一结果异常；修正 CORS 来源通配符匹配，并补齐请求字段和区号格式校验。 |
| 解绑与表单 | 解绑时同时清理号码验证状态和短信 OTP 凭据；登录表单失败后回显输入，但不回显密码与验证码。 |
| 依赖与体积 | 升级 BouncyCastle、阿里云 SDK、org.json、Lombok 等依赖；移除 okhttp，改用 JDK 原生解析 `redirect_uri` 查询参数。不保留未经构建产物核实的历史 jar 体积数字。 |
| 阿里云打包 | 阿里云模块不再捆绑 BouncyCastle，排除 SDK 传递引入的相关依赖，运行时统一使用 Keycloak 自带版本，修复生产模式启动时的类冲突。 |
| 测试 | 新增核心逻辑单元测试和基于 Testcontainers 的 Keycloak 集成测试模块。 |

## 2.0.0

| 类别 | 变更 |
|---|---|
| API 契约 | 统一短信与人机验证接口的响应结构，使用标准 HTTP 状态码表达成功或失败，不再以 HTTP 200 配合 `status` 字段统一表示业务结果。 |
| 成功响应 | 成功时直接返回数据对象，移除 `status` 包装；发送验证码的时间字段改为 `expiresIn`、`resendExpires`，绑定与解绑成功使用 HTTP 204 空响应。 |
| 错误响应 | 引入统一错误模型，以 `code`、`message`、`timestamp` 及可选 `details` 表达错误，替代 `error`、`errormsg`。后续版本继续完善具体错误映射。 |
| 人机验证 | 加入腾讯云验证码支持；配置响应使用 JSON 对象和统一配置字段。 |
| 兼容性 | **破坏性更新**：v1.x 前端需要同步调整接口调用、成功状态判断、字段名和错误处理；不能继续依赖 `status`。迁移步骤见 [API.md](./API.md)。 |

## 1.2.x（旧版本）

以下记录以仓库 `v1.2.1` 源码为历史参照，不代表当前接口。

| 类别 | 历史行为 |
|---|---|
| HTTP 状态 | 短信接口的常规业务成功与失败均通过 HTTP 200 返回，并非当前标准状态码契约。解析异常等非业务失败仍可能返回 HTTP 500，不能理解为所有请求绝对只返回 200。 |
| 业务状态 | 使用 `status` 数值表示结果，包括 `1`、`0`、`-1`、`-2`。 |
| 错误字段 | 业务错误同时包含 `error`、`errormsg` 两个字段。 |
| 时间字段 | 发送验证码响应使用 `expires_in`、`resend_expires`，查询重发时间使用 `resend_expire`；当前字段及响应结构以 [API.md](./API.md) 为准。 |
