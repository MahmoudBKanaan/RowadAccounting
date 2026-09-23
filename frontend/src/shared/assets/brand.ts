/** The supplied Arabic mark is the approved app artwork. Preserve its PNG colors. */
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
  monogram: "/assets/logos/rowad-mark.png",
  minimumScreenWidthPx: 120,
  minimumPrintWidthMm: 35,
};
