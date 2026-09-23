/** Convert Arabic-Indic and Eastern Arabic/Persian digits, leaving all other text untouched. */
export function normalizeDigits(value: string): string {
  return value.replace(/[\u0660-\u0669\u06f0-\u06f9]/g, (digit) => {
    const code = digit.charCodeAt(0);
    return String.fromCharCode(48 + code - (code <= 0x0669 ? 0x0660 : 0x06f0));
  });
}
