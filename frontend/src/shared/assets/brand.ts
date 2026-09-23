/** Approved artwork is pending intake; never substitute the older Latin mark. */
type BrandAssets = {
  fullColor: string | null;
  fullMonochrome: string | null;
  monogram: string | null;
  minimumScreenWidthPx: number;
  minimumPrintWidthMm: number;
};

export const brandAssets: BrandAssets = {
  fullColor: null,
  fullMonochrome: null,
  monogram: null,
  minimumScreenWidthPx: 120,
  minimumPrintWidthMm: 35,
};
