import { z } from "zod";

/** Arabic messages are explicit; browser/framework English defaults are not UI copy. */
export function requiredText(label: string, maxLength: number) {
  return z.string({ error: `${label} مطلوب` })
    .trim()
    .min(1, { error: `${label} مطلوب` })
    .refine((value) => Array.from(value).length <= maxLength, {
      error: `${label} يجب ألا يتجاوز ${maxLength} حرفاً`,
    });
}

export { zodResolver } from "@hookform/resolvers/zod";
