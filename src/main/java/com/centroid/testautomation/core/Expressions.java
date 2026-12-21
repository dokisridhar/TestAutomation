package com.centroid.testautomation.core;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The inside of a {@code {...}} placeholder that is not a plain variable name: dates and arithmetic.
 *
 * <pre>
 *   {today}  {today+1}  {today-7}  {today+1m}  {today+1y}  {today+2w}   dates (units: d w m y; now also h mi)
 *   {today+1:yyyy-MM-dd}  {now:HH:mm}                                      explicit format after the first colon
 *   {needby+1}                                                              a variable that holds a date
 *   {req+1}  {qty*2}  {(a+b)/2}  {total-{fee}}  {req:000000}  {amt:0.00}   numbers (BigDecimal; format = DecimalFormat)
 * </pre>
 *
 * Without a format a date uses {@code date.format} (default {@code dd-MMM-yyyy}); a date taken from a variable keeps the
 * format it was written in. {@code run.date=yyyy-MM-dd} makes "today" a fixed day.
 */
public final class Expressions {

    /** A placeholder that needs a variable nobody has captured. */
    public static final class MissingVariable extends RuntimeException {
        private final String name;

        MissingVariable(String name) {
            super("No value for {" + name + "}");
            this.name = name;
        }

        public String name() {
            return name;
        }
    }

    public static final String DEFAULT_DATE_FORMAT = "dd-MMM-yyyy";

    private static final Pattern IDENT = Pattern.compile("[A-Za-z][A-Za-z0-9_.]*(?:\\[[A-Za-z0-9]+])?");
    private static final String OFFSETS = "((?:\\s*[+-]\\s*\\d+\\s*(?:mi|[dwmyh])?)*)";
    private static final Pattern DATE_BASE = Pattern.compile("(today|now)" + OFFSETS, Pattern.CASE_INSENSITIVE);
    private static final Pattern VAR_DATE = Pattern.compile("(" + IDENT.pattern() + ")" + "((?:\\s*[+-]\\s*\\d+\\s*(?:mi|[dwmyh])?)+)");
    private static final Pattern OFFSET = Pattern.compile("([+-])\\s*(\\d+)\\s*(mi|[dwmyh])?");

    /** Formats tried, in order, when working out how a recorded date was written. Day-first wins where both fit. */
    private static final List<String> KNOWN = List.of(
            "dd-MMM-yyyy HH:mm:ss", "dd-MMM-yyyy HH:mm", "dd-MMM-yyyy", "d-MMM-yyyy", "dd-MMM-yy",
            "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd", "yyyy/MM/dd",
            "dd/MM/yyyy HH:mm:ss", "dd/MM/yyyy HH:mm", "dd/MM/yyyy", "MM/dd/yyyy HH:mm:ss", "MM/dd/yyyy HH:mm", "MM/dd/yyyy",
            "dd-MM-yyyy", "dd.MM.yyyy", "dd MMM yyyy", "MMM dd, yyyy", "dd-MMM-yyyy hh:mm:ss a");

    private Expressions() {
    }

    // ---- clock --------------------------------------------------------------------------------------------------

    private static volatile Clock clockOverride;

    /** Tests only. {@code null} goes back to the system clock. */
    public static void useClock(Clock clock) {
        clockOverride = clock;
    }

    static LocalDateTime now() {
        Clock c = clockOverride;
        if (c != null) {
            return LocalDateTime.now(c);
        }
        String fixed = System.getProperty("run.date", "").trim();
        if (!fixed.isEmpty()) {
            try {
                return LocalDate.parse(fixed).atTime(java.time.LocalTime.now());
            } catch (java.time.format.DateTimeParseException e) {
                throw new IllegalArgumentException("run.date must be yyyy-MM-dd, not '" + fixed + "'");
            }
        }
        return LocalDateTime.now();
    }

    // ---- date formats -------------------------------------------------------------------------------------------

    private static DateTimeFormatter formatter(String pattern) {
        try {
            return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.ENGLISH);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("'" + pattern + "' is not a valid date format (examples: dd-MMM-yyyy, yyyy-MM-dd, dd/MM/yyyy HH:mm)");
        }
    }

    /** The format a recorded value was written in, or empty when it does not look like a date. */
    public static Optional<String> detectDateFormat(String value) {
        if (value == null || value.isBlank() || value.length() > 30 || !Character.isDigit(value.trim().charAt(0))
                && !Character.isLetter(value.trim().charAt(0))) {
            return Optional.empty();
        }
        String v = value.trim();
        for (String p : KNOWN) {
            try {
                parse(v, p);
                return Optional.of(p);
            } catch (RuntimeException e) {
                // try the next one
            }
        }
        return Optional.empty();
    }

    private static LocalDateTime parse(String text, String pattern) {
        DateTimeFormatter f = formatter(pattern);
        java.time.temporal.TemporalAccessor t = f.parse(text);
        return t.isSupported(java.time.temporal.ChronoField.HOUR_OF_DAY) || t.isSupported(java.time.temporal.ChronoField.HOUR_OF_AMPM)
                ? LocalDateTime.from(t) : LocalDate.from(t).atStartOfDay();
    }

    private static String defaultDateFormat() {
        String f = System.getProperty("date.format", "").trim();
        return f.isEmpty() ? DEFAULT_DATE_FORMAT : f;
    }

    private static LocalDateTime shift(LocalDateTime base, String offsets) {
        LocalDateTime d = base;
        Matcher m = OFFSET.matcher(offsets);
        while (m.find()) {
            long n = Long.parseLong(m.group(2)) * ("-".equals(m.group(1)) ? -1 : 1);
            String unit = m.group(3) == null ? "d" : m.group(3).toLowerCase(Locale.ROOT);
            d = switch (unit) {
                case "w" -> d.plusWeeks(n);
                case "m" -> d.plusMonths(n);
                case "y" -> d.plusYears(n);
                case "h" -> d.plusHours(n);
                case "mi" -> d.plusMinutes(n);
                default -> d.plusDays(n);
            };
        }
        return d;
    }

    // ---- evaluation ---------------------------------------------------------------------------------------------

    /** True when the text starts a date expression ({@code today}, {@code now}). */
    public static boolean isDateExpression(String expr) {
        String head = split(expr)[0].trim();
        return DATE_BASE.matcher(head).matches();
    }

    /** {@code expr} and {@code format} (empty when none): the format starts at the first colon. */
    private static String[] split(String content) {
        int colon = content.indexOf(':');
        return colon < 0 ? new String[] {content, ""} : new String[] {content.substring(0, colon), content.substring(colon + 1).trim()};
    }

    /**
     * @param content what is between the braces, variables inside it already replaced
     * @param lookup  finds a captured variable
     * @return the value, or empty when the text is not a date or arithmetic expression at all (it is then left as typed)
     * @throws MissingVariable          when it needs a variable that has no value
     * @throws IllegalArgumentException when it is clearly meant as an expression but is wrong (bad format, text where a number is needed)
     */
    public static Optional<String> evaluate(String content, Function<String, Optional<String>> lookup) {
        String[] parts = split(content);
        String expr = parts[0].trim();
        String format = parts[1];
        if (expr.isEmpty()) {
            return Optional.empty();
        }
        Matcher d = DATE_BASE.matcher(expr);
        if (d.matches()) {
            boolean now = d.group(1).equalsIgnoreCase("now");
            LocalDateTime when = shift(now(), d.group(2));
            String pattern = !format.isEmpty() ? format : now ? defaultDateFormat() + " HH:mm:ss" : defaultDateFormat();
            return Optional.of(formatter(pattern).format(when));
        }
        if (expr.matches("(?i)(today|now)\\b.*")) {
            throw new IllegalArgumentException("Cannot read {" + content + "}. A date looks like today, today+1, today-7, today+1m, today+1y or now+2h, optionally followed by :format");
        }
        Matcher vd = VAR_DATE.matcher(expr);
        if (vd.matches()) {
            Optional<String> value = lookup.apply(vd.group(1));
            if (value.isPresent() && toNumber(value.get()) == null) {
                String written = detectDateFormat(value.get()).orElseThrow(() -> new IllegalArgumentException(
                        "{" + vd.group(1) + "} is '" + value.get() + "', which is neither a number nor a date I recognise"));
                return Optional.of(formatter(format.isEmpty() ? written : format).format(shift(parse(value.get().trim(), written), vd.group(2))));
            }
        }
        if (!format.isEmpty() && IDENT.matcher(expr).matches()) {
            // {needby:yyyy-MM-dd} writes a date variable in another format; a number takes the number format below
            Optional<String> value = lookup.apply(expr);
            if (value.isPresent() && toNumber(value.get()) == null) {
                Optional<String> written = detectDateFormat(value.get());
                if (written.isPresent()) {
                    return Optional.of(formatter(format).format(parse(value.get().trim(), written.get())));
                }
            }
        }
        if (!looksArithmetic(expr)) {
            return Optional.empty();
        }
        BigDecimal result = new Parser(expr, lookup).run();
        if (!format.isEmpty()) {
            try {
                DecimalFormat df = new DecimalFormat(format, DecimalFormatSymbols.getInstance(Locale.US));
                df.setRoundingMode(RoundingMode.HALF_UP);
                return Optional.of(df.format(result));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("'" + format + "' is not a valid number format (examples: 000000, 0.00, #,##0.00)");
            }
        }
        return Optional.of(result.stripTrailingZeros().toPlainString());
    }

    /** An operator between operands, so that plain text such as {@code {some text}} or JSON is not mistaken for a sum. */
    private static boolean looksArithmetic(String expr) {
        return expr.matches(".*[A-Za-z0-9_\\])]\\s*[-+*/%]\\s*[A-Za-z0-9_(].*") && expr.matches("[A-Za-z0-9_.\\[\\]\\s+\\-*/%()]+");
    }

    private static BigDecimal toNumber(String text) {
        try {
            return new BigDecimal(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Recursive descent: + - over * / % over unary minus over numbers, variables and parentheses. */
    private static final class Parser {
        private final String s;
        private final Function<String, Optional<String>> lookup;
        private int i;

        Parser(String s, Function<String, Optional<String>> lookup) {
            this.s = s;
            this.lookup = lookup;
        }

        BigDecimal run() {
            BigDecimal v = sum();
            skip();
            if (i < s.length()) {
                throw new IllegalArgumentException("Cannot read '" + s.substring(i) + "' in {" + s + "}");
            }
            return v;
        }

        private void skip() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        private boolean eat(char c) {
            skip();
            if (i < s.length() && s.charAt(i) == c) {
                i++;
                return true;
            }
            return false;
        }

        private BigDecimal sum() {
            BigDecimal v = product();
            while (true) {
                if (eat('+')) {
                    v = v.add(product());
                } else if (eat('-')) {
                    v = v.subtract(product());
                } else {
                    return v;
                }
            }
        }

        private BigDecimal product() {
            BigDecimal v = unary();
            while (true) {
                if (eat('*')) {
                    v = v.multiply(unary());
                } else if (eat('/')) {
                    BigDecimal d = unary();
                    if (d.signum() == 0) {
                        throw new IllegalArgumentException("Division by zero in {" + s + "}");
                    }
                    v = v.divide(d, MathContext.DECIMAL64);
                } else if (eat('%')) {
                    BigDecimal d = unary();
                    if (d.signum() == 0) {
                        throw new IllegalArgumentException("Division by zero in {" + s + "}");
                    }
                    v = v.remainder(d);
                } else {
                    return v;
                }
            }
        }

        private BigDecimal unary() {
            if (eat('-')) {
                return unary().negate();
            }
            if (eat('+')) {
                return unary();
            }
            if (eat('(')) {
                BigDecimal v = sum();
                if (!eat(')')) {
                    throw new IllegalArgumentException("Missing ) in {" + s + "}");
                }
                return v;
            }
            skip();
            int start = i;
            Matcher num = Pattern.compile("\\d+(?:\\.\\d+)?").matcher(s);
            if (num.find(i) && num.start() == i) {
                i = num.end();
                return new BigDecimal(num.group());
            }
            Matcher id = IDENT.matcher(s);
            if (id.find(i) && id.start() == i) {
                i = id.end();
                String name = id.group();
                String text = lookup.apply(name).orElseThrow(() -> new MissingVariable(name));
                BigDecimal n = toNumber(text);
                if (n == null) {
                    throw new IllegalArgumentException("{" + name + "} is '" + text + "', not a number, so it cannot be used in {" + s + "}");
                }
                return n;
            }
            throw new IllegalArgumentException("Expected a number or a variable at '" + s.substring(start) + "' in {" + s + "}");
        }
    }
}
