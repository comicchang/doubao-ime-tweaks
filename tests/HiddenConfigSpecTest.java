package com.ooxxcc.doubaoime;

/**
 * HiddenConfigSpec 合法值白名单与元数据不变量回归测试。
 */
public final class HiddenConfigSpecTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        check(!HiddenConfigSpec.ALL_OPTIONS.isEmpty(), "ALL_OPTIONS should not be empty");
        check(HiddenConfigSpec.BY_ID.size() == HiddenConfigSpec.ALL_OPTIONS.size(),
                "Duplicate option IDs detected");

        int checkedTristate = 0;
        int checkedEnum = 0;
        for (HiddenConfigSpec.Option opt : HiddenConfigSpec.ALL_OPTIONS) {
            check(!HiddenConfigSpec.isValidOverrideValue(opt, null), "null must be rejected: " + opt.id);
            check(!HiddenConfigSpec.isValidOverrideValue(opt, ""), "empty must be rejected: " + opt.id);
            check(!HiddenConfigSpec.isValidOverrideValue(opt, HiddenConfigSpec.VALUE_DEFAULT),
                    "VALUE_DEFAULT must be rejected: " + opt.id);
            check(!HiddenConfigSpec.isValidOverrideValue(opt, "999999999"),
                    "out-of-range value must be rejected: " + opt.id);
            check(!HiddenConfigSpec.isValidOverrideValue(opt, "invalid_str"),
                    "garbage string must be rejected: " + opt.id);

            if (opt.valueType == HiddenConfigSpec.ValueType.TRISTATE_BOOL) {
                check(HiddenConfigSpec.isValidOverrideValue(opt, "true"), "tristate true: " + opt.id);
                check(HiddenConfigSpec.isValidOverrideValue(opt, "false"), "tristate false: " + opt.id);
                checkedTristate++;
            } else if (opt.valueType == HiddenConfigSpec.ValueType.ENUM_INT
                    || opt.valueType == HiddenConfigSpec.ValueType.ENUM_LONG) {
                check(opt.choiceValues != null && opt.choiceValues.length > 1,
                        "enum must declare choices: " + opt.id);
                for (String v : opt.choiceValues) {
                    if (HiddenConfigSpec.VALUE_DEFAULT.equals(v)) {
                        check(!HiddenConfigSpec.isValidOverrideValue(opt, v),
                                "default choice must not override: " + opt.id);
                    } else {
                        check(HiddenConfigSpec.isValidOverrideValue(opt, v),
                                "declared enum choice must be valid: " + opt.id + "=" + v);
                    }
                }
                checkedEnum++;
            }
        }

        // 1234 -> 切输入法受皮肤缓存制约，应声明需重启
        HiddenConfigSpec.Option num1234 = HiddenConfigSpec.BY_ID.get("num1234_to_switch_ime");
        check(num1234 != null && num1234.needRestart, "num1234_to_switch_ime must require restart");
        check(!HiddenConfigSpec.isValidOverrideValue(null, "true"), "null option must be rejected");
        check(checkedTristate > 0 && checkedEnum > 0, "expected both tristate and enum options");

        System.out.println("HiddenConfigSpecTest: ALL PASSED (" + HiddenConfigSpec.ALL_OPTIONS.size()
                + " options verified: " + checkedTristate + " tristate, " + checkedEnum + " enum)");
    }
}
