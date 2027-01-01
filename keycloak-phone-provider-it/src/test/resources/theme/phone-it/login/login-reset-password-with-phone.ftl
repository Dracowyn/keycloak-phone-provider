<#-- 测试主题保留账号预填，验证忘记密码页没有泄露手机号对应的用户名。 -->
<form id="phone-reset" action="${url.loginAction}" method="post" data-code-kind="${verificationCodeKind}">
    <input name="username" value="${auth.attemptedUsername!''}">
    <input name="areaCode">
    <input name="phoneNumber">
    <input name="smsCode">
    <button type="submit">${msg("doSubmit")}</button>
</form>
