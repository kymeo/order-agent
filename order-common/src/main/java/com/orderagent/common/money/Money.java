package com.orderagent.common.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Immutable monetary amount strictly represented in integer cents (RMB fen).
 * Floating-point types are intentionally excluded from every constructor and operation.
 */
public record Money(long cents) implements Comparable<Money> {

    public static final Money ZERO = new Money(0L);

    public static Money ofCents(long cents) {
        return new Money(cents);
    }

    public static Money ofYuan(BigDecimal yuan) {
        Objects.requireNonNull(yuan, "yuan must not be null");
        BigDecimal scaled = yuan.multiply(BigDecimal.valueOf(100));
        BigDecimal rounded = scaled.setScale(0, RoundingMode.HALF_UP);
        if (scaled.compareTo(rounded) != 0) {
            throw new IllegalArgumentException("Yuan amount has sub-cent precision: " + yuan);
        }
        return new Money(rounded.longValueExact());
    }

    public static Money ofYuanString(String yuanText) {
        Objects.requireNonNull(yuanText, "yuanText must not be null");
        return ofYuan(new BigDecimal(yuanText.trim()));
    }

    public Money add(Money other) {
        Objects.requireNonNull(other, "other must not be null");
        return new Money(Math.addExact(this.cents, other.cents));
    }

    public Money subtract(Money other) {
        Objects.requireNonNull(other, "other must not be null");
        return new Money(Math.subtractExact(this.cents, other.cents));
    }

    public boolean isPositive() {
        return cents > 0L;
    }

    public boolean isNegative() {
        return cents < 0L;
    }

    public String toYuanString() {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(this.cents, other.cents);
    }
}
