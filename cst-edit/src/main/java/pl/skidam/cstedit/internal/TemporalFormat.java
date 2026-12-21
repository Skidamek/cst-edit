package pl.skidam.cstedit.internal;

import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;

/** Checks and formats dates and times. */
public final class TemporalFormat {
	private TemporalFormat() {}

	/**
	 * Validates that {@code year} is a 4-digit year in {@code 0000..9999}.
	 *
	 * @param year calendar year
	 * @throws EditException if outside {@code 0000..9999}
	 */
	public static void validateYear(int year) {
		if (year < 0 || year > 9999) {
			throw new EditException("dates require 4-digit year 0000..9999, got: " + year);
		}
	}

	/**
	 * Validates that {@code offset} has minute precision (no sub-minute seconds).
	 *
	 * @param offset zone offset
	 * @throws EditException if offset includes seconds
	 */
	public static void validateOffset(ZoneOffset offset) {
		if (offset.getTotalSeconds() % 60 != 0) {
			throw new EditException("timezone offsets cannot include seconds, got: " + offset);
		}
	}

	/**
	 * Formats {@code d} as {@code YYYY-MM-DD}.
	 *
	 * @param d local date
	 * @return formatted date string
	 */
	public static String formatLocalDate(LocalDate d) {
		int year = d.getYear();
		validateYear(year);
		return String.format(Locale.ROOT, "%04d-%02d-%02d", year, d.getMonthValue(), d.getDayOfMonth());
	}

	/**
	 * Formats {@code t} with explicit seconds and trimmed fractional nanoseconds.
	 *
	 * @param t local time
	 * @return formatted time string
	 */
	public static String formatLocalTime(LocalTime t) {
		StringBuilder sb = new StringBuilder(18);
		append2(sb, t.getHour());
		sb.append(':');
		append2(sb, t.getMinute());
		sb.append(':');
		append2(sb, t.getSecond());
		int nano = t.getNano();
		if (nano != 0) {
			sb.append('.');
			String frac = String.format(Locale.ROOT, "%09d", nano);
			int end = frac.length();
			while (end > 1 && frac.charAt(end - 1) == '0') end--;
			sb.append(frac, 0, end);
		}
		return sb.toString();
	}

	/**
	 * Formats {@code dt} as {@code YYYY-MM-DDTHH:MM:SS[.fff]}.
	 *
	 * @param dt local date-time
	 * @return formatted local date-time string
	 */
	public static String formatLocalDateTime(LocalDateTime dt) {
		return formatLocalDate(dt.toLocalDate()) + "T" + formatLocalTime(dt.toLocalTime());
	}

	/**
	 * Formats {@code odt} as a date and time with an offset.
	 *
	 * @param odt offset date-time
	 * @return formatted offset date-time string
	 */
	public static String formatOffsetDateTime(OffsetDateTime odt) {
		ZoneOffset off = odt.getOffset();
		validateOffset(off);
		String offStr = off.getTotalSeconds() == 0 ? "Z" : off.getId();
		return formatLocalDate(odt.toLocalDate()) + "T" + formatLocalTime(odt.toLocalTime()) + offStr;
	}

	private static void append2(StringBuilder sb, int v) {
		sb.append((char) ('0' + (v / 10))).append((char) ('0' + (v % 10)));
	}
}
