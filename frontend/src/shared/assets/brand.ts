/** User-supplied app artwork. Preserve the original PNG pixels and colors. */
type BrandAssets = {
  fullColor: string | null;
  fullMonochrome: string | null;
  monogram: string;
  minimumScreenWidthPx: number;
  minimumPrintWidthMm: number;
};

export const brandAssets: BrandAssets = {
  fullColor: null,
  fullMonochrome: null,
  monogram: "/assets/logos/rowad-mark.png?v=f8f95d4641b53617",
  minimumScreenWidthPx: 120,
  minimumPrintWidthMm: 35,
};
