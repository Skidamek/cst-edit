package pl.skidam.cstedit.internal;

import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.ErrorKind;
import pl.skidam.cstedit.ParseError;

import java.nio.charset.StandardCharsets;

/**
 * Byte-level UTF-8 helpers over validated text and strict UTF-16 surrogate checks.
 */
public final class Utf8 {
	private Utf8() {}

	/**
	 * Returns the UTF-16 char index of the first unpaired surrogate in {@code text}, or -1 when all
	 * surrogates form valid pairs.
	 *
	 * @param text Java string to inspect
	 * @return char index of first unpaired surrogate, or {@code -1}
	 */
	public static int firstUnpairedSurrogate(String text) {
		int len = text.length();
		for (int i = 0; i < len; i++) {
			char c = text.charAt(i);
			if (Character.isHighSurrogate(c)) {
				if (i + 1 >= len || !Character.isLowSurrogate(text.charAt(i + 1))) {
					return i;
				}
				i++;
			} else if (Character.isLowSurrogate(c)) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * Validates that {@code text} contains no unpaired UTF-16 surrogates.
	 *
	 * @param text Java string to validate
	 * @throws EditException if an unpaired surrogate is present
	 */
	public static void validateUtf16(String text) {
		if (firstUnpairedSurrogate(text) >= 0) {
			throw new EditException("cannot encode unpaired UTF-16 surrogate to UTF-8");
		}
	}

	/**
	 * Strictly encodes {@code text} as UTF-8, rejecting unpaired surrogates.
	 *
	 * @param text Java string to encode
	 * @return UTF-8 bytes
	 * @throws EditException if an unpaired surrogate is present
	 */
	public static byte[] encodeStrict(String text) {
		validateUtf16(text);
		return text.getBytes(StandardCharsets.UTF_8);
	}

	/**
	 * Builds a positioned {@link ParseError} for an unpaired UTF-16 surrogate at {@code badIndex}.
	 *
	 * @param text source string
	 * @param badIndex UTF-16 char index returned by {@link #firstUnpairedSurrogate(String)}
	 * @return positioned {@link ParseError}
	 */
	public static ParseError unpairedSurrogateError(String text, int badIndex) {
		int line = 1;
		int col = 1;
		int byteOffset = 0;
		int i = 0;
		while (i < badIndex) {
			char c = text.charAt(i);
			if (Character.isHighSurrogate(c)) {
				i += 2;
				col++;
				byteOffset += 4;
				continue;
			}
			if (c == '\n') {
				line++;
				col = 1;
				byteOffset++;
				i++;
			} else if (c == '\r') {
				line++;
				col = 1;
				if (i + 1 < badIndex && text.charAt(i + 1) == '\n') {
					byteOffset += 2;
					i += 2;
				} else {
					byteOffset++;
					i++;
				}
			} else {
				col++;
				byteOffset += c < 0x80 ? 1 : (c < 0x800 ? 2 : 3);
				i++;
			}
		}
		return new ParseError(ErrorKind.INVALID_UTF8, "input contains an unpaired UTF-16 surrogate", line, col, byteOffset);
	}

	/**
	 * Returns {@code true} if {@code b} is an ASCII hexadecimal digit.
	 *
	 * @param b ASCII byte
	 * @return {@code true} when {@code 0-9}, {@code a-f}, or {@code A-F}
	 */
	public static boolean isHex(byte b) {
		return b >= '0' && b <= '9' || b >= 'a' && b <= 'f' || b >= 'A' && b <= 'F';
	}

	/**
	 * Returns the numeric value {@code 0..15} of an ASCII hexadecimal digit.
	 *
	 * @param b valid hex digit byte
	 * @return value {@code 0..15}
	 */
	public static int hexValue(byte b) {
		return b <= '9' ? b - '0' : (b & 0xDF) - 'A' + 10;
	}

	/**
	 * Returns the byte length of the UTF-8 sequence starting with {@code lead}, or {@code -1} for an
	 * illegal lead byte.
	 *
	 * @param lead first byte of a UTF-8 sequence
	 * @return sequence length {@code 1..4}, or {@code -1}
	 */
	public static int sequenceLength(byte lead) {
		if (lead >= 0) return 1;
		if ((lead & 0xE0) == 0xC0) return 2;
		if ((lead & 0xF0) == 0xE0) return 3;
		if ((lead & 0xF8) == 0xF0) return 4;
		return -1;
	}

	/**
	 * Decodes one code point at {@code pos}; the caller guarantees a valid, in-bounds UTF-8 sequence.
	 *
	 * @param text validated UTF-8 buffer
	 * @param pos start offset
	 * @return decoded Unicode code point
	 */
	public static int decode(byte[] text, int pos) {
		byte lead = text[pos];
		if (lead >= 0) return lead;
		int length = sequenceLength(lead);
		int cp = lead & (0xFF >> (length + 1));
		for (int i = 1; i < length; i++) cp = cp << 6 | (text[pos + i] & 0x3F);
		return cp;
	}

	/**
	 * Validates the whole buffer as UTF-8, rejecting overlongs, surrogates, and truncated sequences.
	 * Returns the byte offset of the first offending byte, or {@code -1} when valid.
	 *
	 * @param text raw byte buffer
	 * @return first invalid byte offset, or {@code -1}
	 */
	public static int firstInvalidOffset(byte[] text) {
		int i = 0;
		while (i < text.length) {
			byte lead = text[i];
			if (lead >= 0) {
				i++;
				continue;
			}
			int length = sequenceLength(lead);
			if (length < 0) return i;
			if (i + length > text.length) return i;
			byte b1 = text[i + 1];
			if ((b1 & 0xC0) != 0x80) return i;
			int cp = switch (length) {
				case 2 -> (lead & 0x1F) << 6 | (b1 & 0x3F);
				case 3 -> {
					byte b2 = text[i + 2];
					if ((b2 & 0xC0) != 0x80) yield -1;
					yield (lead & 0x0F) << 12 | (b1 & 0x3F) << 6 | (b2 & 0x3F);
				}
				default -> {
					byte b2 = text[i + 2];
					byte b3 = text[i + 3];
					if ((b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) yield -1;
					yield (lead & 0x07) << 18 | (b1 & 0x3F) << 12 | (b2 & 0x3F) << 6 | (b3 & 0x3F);
				}
			};
			if (cp < 0) return i;
			if (length == 2 && cp < 0x80) return i;
			if (length == 3 && cp < 0x800) return i;
			if (length == 4 && cp < 0x10000) return i;
			if (length == 4 && cp > 0x10FFFF) return i;
			if (cp >= 0xD800 && cp <= 0xDFFF) return i;
			i += length;
		}
		return -1;
	}
}
