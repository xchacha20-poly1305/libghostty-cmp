export const pagesUrl = process.env.GHOSTTY_PAGES_URL || 'http://127.0.0.1:4173/';

export function demoUrl(testInfo) {
  const target = testInfo.project.metadata.target;
  return process.env[`GHOSTTY_DEMO_${target.toUpperCase()}_URL`] ||
    new URL(`demo/${target}/`, pagesUrl).href;
}
