const SITE = "https://tomu.foo";

/** The app's own privacy policy, one fixed address per language (others link to them). */
export const PRIVACY_PATHS = { de: "/datenschutz", en: "/privacy" } as const;

/** Imprint on the website and the app's privacy policy, in the given language. */
export const legalLinks = (locale: "de" | "en"): { imprint: string; privacy: string } => ({
  imprint: locale === "en" ? `${SITE}/en/legal-notice` : `${SITE}/impressum`,
  privacy: PRIVACY_PATHS[locale],
});

/** Legal pages are plain text: they must open without the local database, onboarding or a free tab. */
export const isLegalPath = (pathname: string): boolean =>
  Object.values<string>(PRIVACY_PATHS).includes(pathname);
