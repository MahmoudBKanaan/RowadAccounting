/** Business numbers are opaque eight-character strings; never convert to Number. */
export function orderNumberText(value: string): string {
  if (!/^[0-9]{8}$/.test(value)) throw new Error("رقم طلب غير صالح للعرض");
  return value;
}
