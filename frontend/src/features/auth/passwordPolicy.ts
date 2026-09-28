/** Mirrors the server rule for new passwords; the server remains authoritative. */
export function validNewPassword(value: string): boolean {
  const length = Array.from(value).length;
  return length >= 8 && length <= 128 && /\p{Ll}/u.test(value)
    && /\p{Lu}/u.test(value) && /\p{Nd}/u.test(value);
}
