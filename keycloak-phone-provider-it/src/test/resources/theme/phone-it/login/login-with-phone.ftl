<#-- 集成测试专用的最小手机号验证码登录页（Phone Credit Login Form 用）：provider jar 不自带该模板，
     测试只需要表单提交地址、错误消息，以及重新登录时的锁定状态（usernameHidden / registrationDisabled） -->
<!DOCTYPE html>
<html>
<body>
<#if message?has_content>
    <div id="kc-message" class="${message.type}">${message.summary}</div>
</#if>
<#if usernameHidden??>
    <div id="kc-username-hidden"></div>
</#if>
<form id="kc-phone-login-form" action="${url.loginAction}" method="post">
    <input type="hidden" name="loginType" value="phone"/>
    <input type="text" name="phoneNumber"/>
    <input type="text" name="smsCode"/>
    <#if realm.rememberMe && !usernameHidden??>
        <input type="checkbox" name="rememberMe"/>
    </#if>
    <input type="submit" value="submit"/>
</form>
<#if realm.registrationAllowed && !registrationDisabled??>
    <div id="kc-registration-container"><a href="${url.registrationUrl}">register</a></div>
</#if>
</body>
</html>
