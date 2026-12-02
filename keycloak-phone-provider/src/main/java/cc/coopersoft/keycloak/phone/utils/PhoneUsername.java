package cc.coopersoft.keycloak.phone.utils;

import cc.coopersoft.keycloak.phone.providers.spi.ConfigService;
import org.jboss.logging.Logger;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ModelDuplicateException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.KeycloakModelUtils;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把登录表单 / 直授里的「账号」输入解析成号码，并按号码查找唯一的已验证账户。
 * <p>
 * 输入契约：全数字按 {@link ConfigService#defaultAreaCode} 补区号；{@code +} 开头必须写成
 * {@code +86 13800000000} 或 {@code +86-13800000000}（区号与号码之间恰好一个空格或连字符）；
 * 其余写法（邮箱、字母、多个分隔符、{@code 86 138...}）都不是号码。
 * 解析结果还要经 {@link PhoneNumberInput#normalize(String, String)} 校验。
 * <p>
 * 查找顺序固定为用户名 / 邮箱优先：输入同时是某个账户的用户名时，登录的是那个账户，不是号码的主人。
 */
public final class PhoneUsername {

    private static final Logger logger = Logger.getLogger(PhoneUsername.class);

    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern AREA_CODE_NUMBER = Pattern.compile("^\\+(\\d{1,4})[ -](\\d+)$");

    private PhoneUsername() {
    }

    /**
     * 按输入契约解析号码。纯函数，不访问 session。
     *
     * @param input           登录表单或直授里的账号输入
     * @param defaultAreaCode 全数字输入使用的默认区号
     * @param areaLocked      是否锁定区号；为真时只接受默认区号
     * @return 规范化后的号码；不是号码或不合格时为空
     */
    public static Optional<PhoneNumber> parse(String input, int defaultAreaCode, boolean areaLocked) {
        if (input == null) {
            return Optional.empty();
        }
        String trimmed = input.strip();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }

        String areaCode;
        String number;
        Matcher matcher = AREA_CODE_NUMBER.matcher(trimmed);
        if (matcher.matches()) {
            areaCode = matcher.group(1);
            number = matcher.group(2);
        } else if (DIGITS.matcher(trimmed).matches()) {
            areaCode = String.valueOf(defaultAreaCode);
            number = trimmed;
        } else {
            return Optional.empty();
        }

        Optional<PhoneNumber> parsed = PhoneNumberInput.normalize(areaCode, number);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        if (areaLocked && !String.valueOf(defaultAreaCode).equals(parsed.get().getAreaCode())) {
            return Optional.empty();
        }
        return parsed;
    }

    /**
     * 先按用户名 / 邮箱找账户，找不到再按唯一的已验证号码找。
     * <p>
     * 用户名 / 邮箱命中时返回空，让调用方沿用 Keycloak 原有校验；重复账户也返回空，由原逻辑给出
     * Keycloak 自己的提示。按号码找到的账户，其用户名按用户名 / 邮箱规则必须查回它自己，否则返回空。
     * 日志只打号码尾号。
     *
     * @return 按号码找到的账户；输入不是号码、用户名 / 邮箱命中、号码没有唯一已验证账户，
     * 或该账户的用户名查不回它自己时为空
     */
    public static Optional<UserModel> findUser(KeycloakSession session, RealmModel realm, String input) {
        ConfigService config = session.getProvider(ConfigService.class);
        if (config == null) {
            return Optional.empty();
        }
        Optional<PhoneNumber> parsed = parse(input, config.defaultAreaCode, config.areaLocked);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }

        String trimmedInput = input.strip();
        try {
            if (KeycloakModelUtils.findUserByNameOrEmail(session, realm, trimmedInput) != null) {
                return Optional.empty();
            }
        } catch (ModelDuplicateException e) {
            return Optional.empty();
        }

        UserModel user = UserUtils.findUserByPhone(session.users(), realm, parsed.get());
        if (user == null || !usernameResolvesToSelf(session, realm, user, parsed.get())) {
            return Optional.empty();
        }
        logger.debugf("按尾号 %s 的号码找到账户 %s", PhoneNumberMask.tail(parsed.get()), user.getId());
        return Optional.of(user);
    }

    /**
     * 直授的父类拿到用户名后会再按用户名 / 邮箱查一次账户；用户名含 {@code @} 时 Keycloak 先按邮箱找，
     * 恰好是另一个账户的邮箱就会落到那个账户上。查不回号码主人时拒绝按号码登录。
     */
    private static boolean usernameResolvesToSelf(KeycloakSession session, RealmModel realm, UserModel user,
                                                  PhoneNumber phoneNumber) {
        UserModel resolved;
        try {
            resolved = KeycloakModelUtils.findUserByNameOrEmail(session, realm, user.getUsername());
        } catch (ModelDuplicateException e) {
            logger.warnf("尾号 %s 的号码属于账户 %s，但其用户名按用户名 / 邮箱查到多个账户，不按号码登录",
                    PhoneNumberMask.tail(phoneNumber), user.getId());
            return false;
        }
        if (resolved == null || !user.getId().equals(resolved.getId())) {
            logger.warnf("尾号 %s 的号码属于账户 %s，但其用户名按用户名 / 邮箱查到账户 %s，不按号码登录",
                    PhoneNumberMask.tail(phoneNumber), user.getId(), resolved == null ? null : resolved.getId());
            return false;
        }
        return true;
    }
}
