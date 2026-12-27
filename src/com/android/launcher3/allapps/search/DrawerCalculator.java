/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.text.DecimalFormatSymbols;
import java.time.YearMonth;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Recursive descent over a short expression. No implicit multiplication or grouping separators. */
final class DrawerCalculator {
    private static final MathContext MC = new MathContext(96, RoundingMode.HALF_UP);
    private static final Pattern DATE = Pattern.compile(
            "(\\d{1,4})\\s*([./-])\\s*(\\d{1,2})(?:\\s*\\2\\s*(\\d{1,4}))?");
    private static final Pattern PHONE = Pattern.compile(
            "(?:\\d{2,3}-)?\\d{3,4}-\\d{4}|\\+\\d{1,3}[ -]\\d{2,3}[ -]\\d{3,4}[ -]\\d{4}"
                    + "|\\+?\\d*\\s*\\(\\d{2,4}\\)\\s*\\d{3,4}[ -]?\\d{4}");
    private static final Pattern GROUPED = Pattern.compile(
            "(?<![\\d.])\\d{1,3}(?:\\.\\d{3})+(?![\\d.])");

    private static boolean isDate(String text) {
        Matcher date = DATE.matcher(text);
        if (!date.matches()) return false;
        int first = Integer.parseInt(date.group(1));
        int middle = Integer.parseInt(date.group(3));
        int last = date.group(4) == null ? 0 : Integer.parseInt(date.group(4));
        if (first >= 1000 && first <= 2999 && middle >= 1 && middle <= 12) {
            return date.group(4) == null || YearMonth.of(first, middle).isValidDay(last);
        }
        return last >= 1000 && last <= 2999
                && ((first >= 1 && first <= 12 && YearMonth.of(last, first).isValidDay(middle))
                || (middle >= 1 && middle <= 12 && YearMonth.of(last, middle).isValidDay(first)));
    }

    private static String format(BigDecimal value) {
        BigDecimal rounded = value.setScale(10, RoundingMode.HALF_UP);
        if (value.signum() != 0 && value.abs().compareTo(BigDecimal.ONE.scaleByPowerOfTen(-10)) < 0) {
            rounded = value.round(new MathContext(10, RoundingMode.HALF_UP));
        }
        String result = rounded.stripTrailingZeros().toPlainString();
        return result.length() > 40 ? null : result;
    }

    private final String text;
    private int pos;
    private boolean operation;

    private DrawerCalculator(String text) {
        this.text = text;
    }

    static String evaluate(String input, Locale locale) {
        if (input == null || input.length() > 96) return null;
        try {
            StringBuilder normalized = new StringBuilder();
            for (char c : input.toCharArray()) {
                if (c >= '！' && c <= '～') c -= 0xfee0;
                normalized.append(c);
            }
            String text = normalized.toString().trim()
                    .replace('×', '*').replace('÷', '/').replace('−', '-');
            if (isDate(text) || PHONE.matcher(text).matches()) return null;
            boolean comma = DecimalFormatSymbols.getInstance(locale).getDecimalSeparator() == ',';
            if (comma && GROUPED.matcher(text).find()) return null;
            if (comma && !text.contains(".")) text = text.replace(',', '.');
            DrawerCalculator parser = new DrawerCalculator(text);
            BigDecimal value = parser.sum();
            if (!parser.operation || parser.pos != text.length()) return null;
            String result = format(value);
            if (result == null) return null;
            return comma ? result.replace('.', ',') : result;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private boolean take(char c) {
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++;
        if (pos == text.length() || text.charAt(pos) != c) return false;
        pos++;
        return true;
    }

    private BigDecimal sum() {
        BigDecimal n = product();
        while (true) {
            if (take('+')) n = n.add(product(), MC);
            else if (take('-')) n = n.subtract(product(), MC);
            else return n;
            operation = true;
        }
    }

    private BigDecimal product() {
        BigDecimal n = factor();
        while (true) {
            if (take('*')) n = n.multiply(factor(), MC);
            else if (take('/')) n = n.divide(factor(), MC);
            else return n;
            operation = true;
        }
    }

    private BigDecimal factor() {
        if (take('-')) return factor().negate();
        if (take('+')) return factor();
        BigDecimal n;
        if (take('(')) {
            n = sum();
            if (!take(')')) throw new IllegalArgumentException();
        } else {
            int start = pos;
            while (pos < text.length() && Character.isDigit(text.charAt(pos))) pos++;
            if (pos < text.length() && text.charAt(pos) == '.') {
                pos++;
                while (pos < text.length() && Character.isDigit(text.charAt(pos))) pos++;
            }
            n = new BigDecimal(text.substring(start, pos), MC);
        }
        if (take('%')) {
            operation = true;
            n = n.movePointLeft(2);
        }
        if (take('^')) {
            operation = true;
            int power = factor().intValueExact();
            if (power < -100 || power > 100) throw new ArithmeticException();
            n = n.pow(power, MC);
        }
        if (Math.abs(n.scale()) > 128) throw new ArithmeticException();
        return n;
    }
}
