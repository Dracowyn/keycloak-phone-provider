package cc.coopersoft.keycloak.phone.utils;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class PhoneNumberInputTest {

    private static MultivaluedMap<String, String> form(String... keyValues) {
        MultivaluedMap<String, String> formData = new MultivaluedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            formData.add(keyValues[i], keyValues[i + 1]);
        }
        return formData;
    }

    private static String canonical(PhoneNumber phoneNumber) {
        return phoneNumber.getAreaCode() + " " + phoneNumber.getPhoneNumber();
    }

    @Test
    @DisplayName("请求号码按规则表校验：区号允许 + 和前导 0 并规范化，号码只收纯数字；逗号列表、重复区号前缀等变体一律拒绝")
    void normalize_followsRuleTable() {
        // 合格输入 -> 规范化后的「区号 号码」
        Map<String[], String> valid = Map.ofEntries(
                Map.entry(new String[]{"86", "13900000001"}, "86 13900000001"),
                Map.entry(new String[]{" +86 ", "\t13900000001 "}, "86 13900000001"),
                Map.entry(new String[]{"086", "13900000001"}, "86 13900000001"),
                Map.entry(new String[]{"0086", "13900000001"}, "86 13900000001"),
                Map.entry(new String[]{"+0086", "13900000001"}, "86 13900000001"),
                Map.entry(new String[]{"1", "2025550123"}, "1 2025550123"),
                Map.entry(new String[]{"852", "51234567"}, "852 51234567"),
                Map.entry(new String[]{"44", "12345"}, "44 12345"),
                // 区号加号码恰好 15 位
                Map.entry(new String[]{"1", "12345678901234"}, "1 12345678901234"));
        valid.forEach((input, expected) -> {
            Optional<PhoneNumber> result = PhoneNumberInput.normalize(input[0], input[1]);
            assertThat(result).as("%s / %s 应合格", input[0], input[1]).isPresent();
            assertThat(result.get().getAreaCode() + " " + result.get().getPhoneNumber()).isEqualTo(expected);
        });

        String[][] invalid = {
                {"86", "13900000070,13900000071"},
                {"86", "+8613900000050"},
                {"86", "8613900000050"},
                {"86", "139 0000 0001"},
                {"86", "1390000000\n1"},
                {"86", "1390000000"},
                {"86", "23900000001"},
                {"86", "１３９００００００01"},
                {"0", "2025550123"},
                {"000", "2025550123"},
                {"1234", "12345"},
                {"++86", "13900000001"},
                {"8a", "13900000001"},
                {"+", "13900000001"},
                {"1", "1234"},
                {"1", "1234567890123456"},
                {"44", "12345678901234"},
                {null, "13900000001"},
                {"86", null},
                {"86", " "},
        };
        for (String[] input : invalid) {
            assertThat(PhoneNumberInput.normalize(input[0], input[1]))
                    .as("%s / %s 应拒绝", input[0], input[1]).isEmpty();
        }
    }

    @Test
    @DisplayName("表单缺 areaCode 字段时按默认区号补齐")
    void readForm_missingAreaCodeFallsBackToDefault() {
        PhoneNumber raw = PhoneNumberInput.readForm(
                form(PhoneConstants.FIELD_PHONE_NUMBER, "13900000001"), "86");

        assertThat(raw.getAreaCode()).isEqualTo("86");
        assertThat(PhoneNumberInput.normalize(raw).map(PhoneNumberInputTest::canonical))
                .contains("86 13900000001");
    }

    @Test
    @DisplayName("表单 areaCode 为空白时按默认区号补齐")
    void readForm_blankAreaCodeFallsBackToDefault() {
        PhoneNumber raw = PhoneNumberInput.readForm(
                form(PhoneConstants.FIELD_AREA_CODE, "  ", PhoneConstants.FIELD_PHONE_NUMBER, "13900000001"),
                "86");

        assertThat(raw.getAreaCode()).isEqualTo("86");
        assertThat(PhoneNumberInput.normalize(raw).map(PhoneNumberInputTest::canonical))
                .contains("86 13900000001");
    }

    @Test
    @DisplayName("旧字段 area_code 已带区号时保持原值，不被默认区号覆盖")
    void readForm_legacyAreaCodeIsKept() {
        PhoneNumber raw = PhoneNumberInput.readForm(
                form(PhoneConstants.LEGACY_FIELD_AREA_CODE, "852",
                        PhoneConstants.LEGACY_FIELD_PHONE_NUMBER, "51234567"),
                "86");

        assertThat(raw.getAreaCode()).isEqualTo("852");
        assertThat(PhoneNumberInput.normalize(raw).map(PhoneNumberInputTest::canonical))
                .contains("852 51234567");
    }

    @Test
    @DisplayName("区号有值但不合格时不被默认区号替换，照旧拒绝")
    void readForm_invalidAreaCodeIsNotReplaced() {
        PhoneNumber raw = PhoneNumberInput.readForm(
                form(PhoneConstants.FIELD_AREA_CODE, "abc", PhoneConstants.FIELD_PHONE_NUMBER, "13900000001"),
                "86");

        assertThat(raw.getAreaCode()).isEqualTo("abc");
        assertThat(PhoneNumberInput.normalize(raw)).isEmpty();
    }

    @Test
    @DisplayName("areaCode 为空白时先采用旧字段 area_code，不落到默认区号")
    void readForm_blankAreaCodeFallsBackToLegacyBeforeDefault() {
        PhoneNumber raw = PhoneNumberInput.readForm(
                form(PhoneConstants.FIELD_AREA_CODE, "",
                        PhoneConstants.LEGACY_FIELD_AREA_CODE, "852",
                        PhoneConstants.FIELD_PHONE_NUMBER, "51234567"),
                "86");

        assertThat(raw.getAreaCode()).isEqualTo("852");
        assertThat(PhoneNumberInput.normalize(raw).map(PhoneNumberInputTest::canonical))
                .contains("852 51234567");
    }

    @Test
    @DisplayName("新旧区号字段都为空白时补默认区号")
    void readForm_blankAreaCodeAndLegacyFallBackToDefault() {
        PhoneNumber raw = PhoneNumberInput.readForm(
                form(PhoneConstants.FIELD_AREA_CODE, "  ",
                        PhoneConstants.LEGACY_FIELD_AREA_CODE, "  ",
                        PhoneConstants.FIELD_PHONE_NUMBER, "13900000001"),
                "86");

        assertThat(raw.getAreaCode()).isEqualTo("86");
        assertThat(PhoneNumberInput.normalize(raw).map(PhoneNumberInputTest::canonical))
                .contains("86 13900000001");
    }

    @Test
    @DisplayName("号码缺失时补默认区号后仍为空号码；未配置默认区号时缺区号不补")
    void readForm_missingNumberOrNoDefaultStillEmpty() {
        PhoneNumber withDefault = PhoneNumberInput.readForm(
                form(PhoneConstants.FIELD_AREA_CODE, "86"), "86");
        assertThat(withDefault.isEmpty()).isTrue();

        PhoneNumber withoutDefault = PhoneNumberInput.readForm(
                form(PhoneConstants.FIELD_PHONE_NUMBER, "13900000001"), null);
        assertThat(withoutDefault.isEmpty()).isTrue();
    }
}
