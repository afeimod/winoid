import config from './playwright.config.mjs';
export default {...config,use:{...config.use,launchOptions:{executablePath:'/root/.cache/ms-playwright/chromium_headless_shell-1169/chrome-linux/headless_shell',args:['--no-sandbox','--disable-dev-shm-usage']}}};
