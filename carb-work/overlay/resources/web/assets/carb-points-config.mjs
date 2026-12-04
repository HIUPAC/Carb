// The installer configures this origin and its CSP allowance together in index.html.
export const pointsApiOrigin = globalThis.document?.querySelector('meta[name="carb-points-api-origin"]')?.content || '';
