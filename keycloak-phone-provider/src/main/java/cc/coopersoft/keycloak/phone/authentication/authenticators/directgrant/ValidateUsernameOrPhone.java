package cc.coopersoft.keycloak.phone.authentication.authenticators.directgrant;

import cc.coopersoft.keycloak.phone.utils.PhoneUsername;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.authenticators.directgrant.ValidateUsername;
import org.keycloak.models.UserModel;

import java.util.Optional;

/**
 * 直授的用户名校验：先按 Keycloak 原逻辑取 {@code username}，用户名 / 邮箱都找不到账户时，
 * 再按唯一的已验证手机号识别用户并把用户名交给父类的密码校验。父类会按这个用户名重新查找账户，
 * {@link PhoneUsername#findUser} 已确认它查回的就是号码主人。
 * <p>
 * 找不到人时不另加分支：父类已经做了 dummy hash 与 {@code invalid_grant}，响应与未知用户完全一致。
 */
public class ValidateUsernameOrPhone extends ValidateUsername {

    /**
     * provider ID 会写进 {@code AUTHENTICATION_EXECUTION.AUTHENTICATOR}（{@code VARCHAR(36)}），
     * 不能超过 36 个字符，否则导入流程或添加执行器时数据库直接拒绝。
     */
    public static final String PROVIDER_ID = "direct-grant-validate-username-phone";

    @Override
    protected String retrieveUsername(AuthenticationFlowContext context) {
        String username = super.retrieveUsername(context);
        if (username == null) {
            return null;
        }
        Optional<UserModel> user = PhoneUsername.findUser(context.getSession(), context.getRealm(), username);
        return user.map(UserModel::getUsername).orElse(username);
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public String getDisplayType() {
        return "Username, Email or Phone Validation";
    }

    @Override
    public String getHelpText() {
        return "Validates the username, email or the unique verified phone number of the user.";
    }
}
