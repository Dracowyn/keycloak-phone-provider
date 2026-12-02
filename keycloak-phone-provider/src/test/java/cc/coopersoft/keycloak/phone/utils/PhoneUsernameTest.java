package cc.coopersoft.keycloak.phone.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class PhoneUsernameTest {

    /** 测试号码：与 {@code user()} 里的假数据同一风格，不对应任何真实用户。 */
    private static final String NUMBER = "13900000001";

    @ParameterizedTest(name = "{0} / 默认区号 {1} / 锁定 {2} -> {3} {4}")
    @MethodSource("cases")
    @DisplayName("账号输入按契约解析成号码：纯数字补默认区号，+ 开头只认一个空格或连字符，其余写法一律拒绝")
    void parse_followsContract(String input, int defaultAreaCode, boolean areaLocked,
                               String expectedAreaCode, String expectedNumber) {
        Optional<PhoneNumber> parsed = PhoneUsername.parse(input, defaultAreaCode, areaLocked);
        if (expectedNumber == null) {
            assertThat(parsed).as("%s 不应被当成号码", input).isEmpty();
        } else {
            assertThat(parsed).as("%s 应解析为 %s %s", input, expectedAreaCode, expectedNumber).isPresent();
            assertThat(parsed.get().getAreaCode()).isEqualTo(expectedAreaCode);
            assertThat(parsed.get().getPhoneNumber()).isEqualTo(expectedNumber);
        }
    }

    private static Stream<Arguments> cases() {
        return Stream.of(
                // 纯数字：补默认区号
                Arguments.of(NUMBER, 86, false, "86", NUMBER),
                Arguments.of(" " + NUMBER + " ", 1, false, "1", NUMBER),
                // + 开头：区号与号码之间恰好一个空格或连字符
                Arguments.of("+86 " + NUMBER, 1, false, "86", NUMBER),
                Arguments.of("+86-" + NUMBER, 852, false, "86", NUMBER),
                // 不符合输入契约的写法
                Arguments.of("+8613800138000", 86, false, null, null),
                Arguments.of("86 13800138000", 86, false, null, null),
                Arguments.of("86 " + NUMBER, 86, false, null, null),
                Arguments.of("+86  " + NUMBER, 86, false, null, null),
                Arguments.of("alice@example.com", 86, false, null, null),
                Arguments.of(" ", 86, false, null, null),
                Arguments.of(null, 86, false, null, null),
                // 区号 86 要求 1 开头的 11 位
                Arguments.of("23900000001", 86, false, null, null),
                // 锁定区号时只接受默认区号；区号先去掉前导 0 再比较
                Arguments.of("+1 " + NUMBER, 86, true, null, null),
                Arguments.of("+86 " + NUMBER, 86, true, "86", NUMBER),
                Arguments.of("+0086 " + NUMBER, 86, true, "86", NUMBER));
    }
}
