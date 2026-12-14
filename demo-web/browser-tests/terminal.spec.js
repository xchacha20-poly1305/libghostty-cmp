import {writeFile} from 'node:fs/promises';
import {test, expect, terminalEditor} from './fixtures.js';
import {demoUrl} from './urls.js';

const screen = page => page.locator('#demo-terminal');
const size = page => page.getByText(/\d+\s*×\s*\d+/);
const PROMPT_RE = /[#\$]\s*$/;

async function command(page, text) {
  await expect(screen(page)).toHaveAttribute('aria-label', PROMPT_RE);
  await page.keyboard.insertText(text);
  // Firefox's insertText can produce an IME commit; wait until the terminal receives it before Enter.
  await expect.poll(async () => (await screen(page).getAttribute('aria-label'))?.endsWith(text)).toBe(true);
  await page.keyboard.press('Enter');
}

async function focusTerminal(page, timeout) {
  const canvas = page.locator('canvas');
  const box = await canvas.boundingBox();
  await canvas.click({position: {x: 48, y: Math.round((box?.height || 900) * 0.55)}});
  await expect(terminalEditor(page)).toBeFocused({timeout});
  await expect(terminalEditor(page)).toBeVisible({timeout});
}

// Compose draws chrome on the Skia canvas and exposes actions through its a11y nodes.
function chromeButton(page, name) {
  return page.getByRole('button', {name});
}

async function clickChrome(page, name) {
  // The a11y tree has pointer-events:none. A forced mouse click hits the canvas,
  // not this node; dispatch to the semantic action explicitly in every browser.
  await chromeButton(page, name).dispatchEvent('click');
}

test.beforeEach(async ({page}, testInfo) => {
  const remote = [];
  page.on('request', request => { if (/^https?:/.test(request.url())) remote.push(request.url()); });
  page.on('pageerror', error => { throw error; });
  await page.addInitScript(() => {
    try {
      localStorage.removeItem('ghostty-demo-language');
      localStorage.removeItem('ghostty-demo-theme');
      localStorage.removeItem('ghostty-demo-copy-on-select');
    } catch (error) {}
  });
  const targetUrl = demoUrl(testInfo);
  const allowedOrigin = new URL(targetUrl).origin;
  await page.goto(targetUrl);
  await expect(page.locator('html')).toHaveAttribute('data-kotlin-target', testInfo.project.metadata.target);
  await expect(page.locator('body')).toHaveAttribute('data-ready', 'true');
  await expect(screen(page)).toHaveAttribute('aria-label', PROMPT_RE);
  await page.bringToFront();
  await focusTerminal(page);
  expect(remote.filter(url => !url.startsWith(allowedOrigin) && !/fonts\.googleapis\.com|fonts\.gstatic\.com|jsdelivr\.net/.test(url))).toEqual([]);
});

test('keyboard, Chinese text, clear focus and Tab completion', async ({page}) => {
  await command(page, 'echo keyboard 中文');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nkeyboard 中文\n/);
  await clickChrome(page, /^Clear$/);
  await expect(screen(page)).toHaveAttribute('aria-label', /^[^\n]*[#\$]\s*$/);
  await page.keyboard.type('pw');
  await expect(screen(page)).toHaveAttribute('aria-label', /[#\$]\s*pw$/);
  await page.keyboard.press('Tab');
  await expect(screen(page)).toHaveAttribute('aria-label', /[#\$]\s*pwd$/);
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', /\n\/root\n/);
  await page.keyboard.type('ls /etc/prof');
  await expect(screen(page)).toHaveAttribute('aria-label', /[#\$]\s*ls \/etc\/prof$/);
  await page.keyboard.press('Tab');
  await expect(screen(page)).toHaveAttribute('aria-label', /[#\$]\s*ls \/etc\/profile$/);
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', /\n\/etc\/profile\n/);
});

test('showcase, emoji shaping, command history and control bytes', async ({page}) => {
  await command(page, 'sh scripts/showcase.sh');
  await expect(screen(page)).toHaveAttribute('aria-label', /👻 Ghostty · 中文测试 · 日本語 · 👨‍👩‍👧‍👦 👍🏽 🇨🇳 🇺🇳/);
  await page.screenshot({path: `test-results/showcase-${test.info().project.name}.png`});
  await clickChrome(page, /^Clear$/);
  await expect(screen(page)).toHaveAttribute('aria-label', /^[^\n]*[#\$]\s*$/);
  await command(page, 'echo -e "12345\\rABC"');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nABC45\n/);
  await page.keyboard.press('ArrowUp');
  await expect(screen(page)).toHaveAttribute('aria-label', /echo -e "12345\\rABC"$/);
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', /ABC45\n.*echo -e "12345\\rABC"\nABC45\n/s);
});

test('composition commits once and resize preserves terminal content', async ({page}) => {
  await page.keyboard.type('echo ');
  await expect(screen(page)).toHaveAttribute('aria-label', /[#\$]\s*echo$/);
  const editor = terminalEditor(page);
  await editor.evaluate(element => {
    element.dispatchEvent(new CompositionEvent('compositionstart', {data: '', bubbles: true}));
    element.dispatchEvent(new InputEvent('beforeinput', {inputType: 'insertCompositionText', data: '你好', isComposing: true, bubbles: true, cancelable: true}));
    element.dispatchEvent(new CompositionEvent('compositionupdate', {data: '你好', bubbles: true}));
    element.dispatchEvent(new CompositionEvent('compositionend', {data: '你好', bubbles: true}));
  });
  // Compose batches native IME events per animation frame; submit only after composition has committed.
  await expect(screen(page)).toHaveAttribute('aria-label', /echo 你好$/);
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', /\n你好\n/);
  const oldSize = await size(page).textContent();
  await page.setViewportSize({width: 600, height: 850});
  await expect(size(page)).not.toHaveText(oldSize);
  await expect(screen(page)).toHaveAttribute('aria-label', /你好/);
  await focusTerminal(page);
  await command(page, 'echo resized');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nresized\n/);
});

async function pasteText(page, text) {
  await page.evaluate(text => {
    const clipboardData = new DataTransfer();
    clipboardData.setData('text/plain', text);
    const event = new ClipboardEvent('paste', {clipboardData, bubbles: true, cancelable: true, composed: true});
    // Firefox discards the constructor's data on synthetic clipboard events.
    Object.defineProperty(event, 'clipboardData', {value: clipboardData});
    document.dispatchEvent(event);
  }, text);
}

test('paste events send text through terminal paste encoding', async ({page}) => {
  await pasteText(page, 'echo pasted');
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', /\npasted\n/);
});

test('paste confirmation follows bracketed mode and sends only approved text', async ({page}, testInfo) => {
  const cancelButton = chromeButton(page, /^Cancel$/);
  // The modal replaces the page's accessibility tree. Read the demo's live terminal through
  // Ghostty's viewport operation so assertions also work while the dialog is open.
  await page.evaluate(() => {
    const core = globalThis.__libghosttyWasm;
    let terminal;
    globalThis.__libghosttyWasm = {
      ...core,
      ghostty_call(op, handle, ...args) {
        if (op === 2) terminal = handle; // write
        return core.ghostty_call(op, handle, ...args);
      },
    };
    globalThis.readPasteTestViewport = () => {
      if (!terminal) return '';
      core.ghostty_call(30, terminal, 0, 0, 0, 0, 0, 0, 0, 0); // viewport_text
      return new TextDecoder().decode(new Uint8Array(
        core.memory.buffer, core.ghostty_result_ptr(), core.ghostty_result_len(),
      )).trimEnd();
    };
  });
  const viewport = () => page.evaluate(() => globalThis.readPasteTestViewport());
  async function clickDialogButton(name) {
    const button = page.getByRole('dialog').getByRole('button', {name});
    await expect(button).toBeVisible();
    // Compose positions the accessibility node over the corresponding button on the dialog canvas.
    const box = await button.boundingBox();
    await page.mouse.click(box.x + box.width / 2, box.y + box.height / 2);
  }

  // Enable bracketed paste mode first (BusyBox ash starts with mode 2004 off).
  await command(page, 'printf "\\033[?2004h"');
  await expect.poll(viewport).toMatch(/2004h".*[#\$]\s*$/s);

  await pasteText(page, 'echo bracketed\necho paste\n');
  await expect(cancelButton).toHaveCount(0);
  await expect.poll(viewport).toMatch(/\npaste\n.*[#\$]\s*$/s);

  const beforeCancel = await viewport();
  await pasteText(page, 'echo cancelled\x1b[201~\n');
  await expect(cancelButton).toBeVisible();
  await expect(page.getByText(/echo cancelled␛\[201~/)).toBeVisible();
  expect(await viewport()).toBe(beforeCancel);
  await clickDialogButton(/^Cancel$/);
  // A closing Compose dialog can still intercept the first pointer event during its exit animation.
  await expect(() => focusTerminal(page, 500)).toPass({timeout: 5000});
  expect(await viewport()).toBe(beforeCancel);

  await command(page, 'printf "\\033[?2004l"');
  await expect.poll(viewport).toMatch(/2004l".*[#\$]\s*$/s);
  const beforeApproval = await viewport();
  await pasteText(page, 'echo approved one\necho approved two\r');
  await expect(cancelButton).toBeVisible();
  expect(await viewport()).toBe(beforeApproval);
  await page.screenshot({path: testInfo.outputPath('paste-confirmation.png')});
  await clickDialogButton(/^Paste$/);
  await expect.poll(viewport).toMatch(/\napproved one\n.*\napproved two\n/s);
  await page.screenshot({path: testInfo.outputPath('paste-approved.png')});
});

test('OSC 52 clipboard writes require confirmation', async ({page}) => {
  await page.evaluate(() => {
    globalThis.clipboardWrites = [];
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: {
        writeText: text => {
          globalThis.clipboardWrites.push(text);
          return Promise.resolve();
        },
        readText: () => Promise.resolve(''),
      },
    });
  });
  const copiedFeedback = page.getByText('Copied to clipboard', {exact: true});

  const firstDialog = page.waitForEvent('dialog');
  const firstTyping = command(page, 'echo -e "\\e]52;c;SGVsbG8=\\x07"');
  const firstPrompt = await firstDialog;
  expect(firstPrompt.type()).toBe('confirm');
  expect(firstPrompt.message()).toContain('replace your clipboard');
  await firstPrompt.dismiss();
  await firstTyping;
  expect(await page.evaluate(() => globalThis.clipboardWrites)).toEqual([]);
  await expect(copiedFeedback).toBeHidden();

  const secondDialog = page.waitForEvent('dialog');
  const secondTyping = command(page, 'echo -e "\\e]52;c;SGVsbG8=\\x07"');
  const secondPrompt = await secondDialog;
  expect(secondPrompt.type()).toBe('confirm');
  expect(secondPrompt.message()).toContain('replace your clipboard');
  await secondPrompt.accept();
  await secondTyping;
  await expect.poll(() => page.evaluate(() => globalThis.clipboardWrites)).toEqual(['Hello']);
  await expect(copiedFeedback).toBeVisible();

  await command(page, 'echo still running');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nstill running\n/);
});

for (const waitForApproval of [false, true]) {
  test(`paste button uses the asynchronous clipboard host${waitForApproval ? ' after approval' : ''}`, async ({page}) => {
    const beforePaste = await screen(page).getAttribute('aria-label');
    await page.evaluate(waitForApproval => {
      globalThis.clipboardReadCount = 0;
      Object.defineProperty(navigator, 'clipboard', {configurable: true, value: {
        readText: () => {
          globalThis.clipboardReadCount++;
          // Firefox's native Paste menu leaves readText pending until the user approves.
          // It is browser UI, outside Playwright's page locators, so model that boundary here.
          return waitForApproval
            ? new Promise(resolve => { globalThis.approveClipboardRead = resolve; })
            : Promise.resolve('echo async paste');
        }
      }});
    }, waitForApproval);
    await clickChrome(page, /^Paste$/);
    await expect.poll(() => page.evaluate(() => globalThis.clipboardReadCount)).toBe(1);
    if (waitForApproval) {
      await expect(screen(page)).toHaveAttribute('aria-label', beforePaste);
      await page.evaluate(() => globalThis.approveClipboardRead('echo async paste'));
    }
    await expect(screen(page)).toHaveAttribute('aria-label', /echo async paste$/);
    await expect(terminalEditor(page)).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(screen(page)).toHaveAttribute('aria-label', /\nasync paste\n/);
    expect(await page.evaluate(() => globalThis.clipboardReadCount)).toBe(1);
  });
}

test('clipboard unavailability and denied access recover before a successful paste', async ({page}) => {
  for (const mode of ['unavailable', 'unsupported', 'denied']) {
    await page.evaluate(mode => {
      const clipboard = mode === 'unavailable' ? undefined
        : mode === 'unsupported' ? {}
        : {readText: () => Promise.reject(new DOMException('Denied', 'NotAllowedError'))};
      Object.defineProperty(navigator, 'clipboard', {configurable: true, value: clipboard});
    }, mode);
    await clickChrome(page, /^Paste$/);
    await expect(terminalEditor(page)).toBeFocused();
    await command(page, `echo recovered-${mode}`);
    await expect(screen(page)).toHaveAttribute('aria-label', new RegExp(`\\nrecovered-${mode}\\n`));
  }
  await page.evaluate(() => {
    Object.defineProperty(navigator, 'clipboard', {configurable: true, value: {
      readText: () => Promise.resolve('echo clipboard recovered')
    }});
  });
  await clickChrome(page, /^Paste$/);
  await expect(screen(page)).toHaveAttribute('aria-label', /echo clipboard recovered$/);
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nclipboard recovered\n/);
});

test('browser paste shortcut does not also read the clipboard API', async ({page}) => {
  await page.evaluate(() => {
    globalThis.clipboardReadCount = 0;
    Object.defineProperty(navigator, 'clipboard', {configurable: true, value: {
      readText: () => { globalThis.clipboardReadCount++; return Promise.resolve('duplicate'); }
    }});
  });
  await terminalEditor(page).evaluate(editor => {
    editor.dispatchEvent(new KeyboardEvent('keydown', {key: 'V', code: 'KeyV', ctrlKey: true, shiftKey: true, bubbles: true, composed: true}));
    const clipboardData = new DataTransfer();
    clipboardData.setData('text/plain', 'echo once');
    const event = new ClipboardEvent('paste', {clipboardData, bubbles: true, cancelable: true, composed: true});
    // Firefox discards the constructor's data on synthetic clipboard events.
    Object.defineProperty(event, 'clipboardData', {value: clipboardData});
    editor.dispatchEvent(event);
    editor.dispatchEvent(new KeyboardEvent('keyup', {key: 'V', code: 'KeyV', ctrlKey: true, shiftKey: true, bubbles: true, composed: true}));
  });
  await expect(screen(page)).toHaveAttribute('aria-label', /echo once$/);
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nonce\n/);
  expect(await page.evaluate(() => globalThis.clipboardReadCount)).toBe(0);
});

test.describe('browser language and color scheme defaults', () => {
  test.use({locale: 'zh-CN', colorScheme: 'light'});
  test('chrome follows Chinese locale and light appearance', async ({page}) => {
    await expect(chromeButton(page, /^清屏$/)).toBeVisible();
    await expect(chromeButton(page, /^粘贴$/)).toBeVisible();
    await expect(chromeButton(page, /^跟随系统$/)).toBeVisible();
    await expect(page.getByRole('switch', {name: '选中时复制', exact: true})).toBeVisible();
    await expect.poll(() => page.evaluate(() => getComputedStyle(document.body).backgroundColor)).toBe('rgb(250, 250, 251)');
  });
});


test('compact layout extra keys complete, recall and cancel input without losing focus', async ({page}) => {
  await expect(chromeButton(page, /^TAB$/)).toHaveCount(0);
  await page.setViewportSize({width: 412, height: 850});
  await expect(chromeButton(page, /^TAB$/)).toBeVisible();
  await expect(page.locator('canvas')).toHaveJSProperty('clientHeight', 850);
  await focusTerminal(page);
  await page.keyboard.type('pw');
  await expect(screen(page)).toHaveAttribute('aria-label', /[#\$]\s*pw$/);
  const tab = await chromeButton(page, /^TAB$/).boundingBox();
  await page.mouse.click(tab.x + tab.width / 2, tab.y + tab.height / 2);
  await expect(terminalEditor(page)).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', /\n\/root\n/);
  await clickChrome(page, /^▲$/);
  await expect(screen(page)).toHaveAttribute('aria-label', /[#\$]\s*pwd$/);
  await clickChrome(page, /^CTRL$/);
  await page.keyboard.type('c');
  await expect(screen(page)).toHaveAttribute('aria-label', /\^C\n+[^\n]*[#\$]\s*$/);
  await command(page, 'echo ordinary');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nordinary\n/);
  await page.setViewportSize({width: 1280, height: 900});
  await expect(chromeButton(page, /^TAB$/)).toHaveCount(0);
});


test('Ctrl hover underlines links and releasing Ctrl restores the text', async ({page}) => {
  await clickChrome(page, /^Clear$/);
  await expect(screen(page)).toHaveAttribute('aria-label', /^[^\n]*[#\$]\s*$/);
  await command(page, 'echo https://example.com');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nhttps:\/\/example\.com\n/);
  const box = await screen(page).boundingBox();
  const dimensions = (await size(page).textContent()).match(/(\d+)\s*×\s*(\d+)/);
  const cellWidth = (box.width - 36) / Number(dimensions[1]);
  const cellHeight = (box.height - 36) / Number(dimensions[2]);
  // The URL is on row 1 after clearing. Capture its right half, away from the prompt cursor.
  const clip = {
    x: Math.ceil(box.x + 18 + 12 * cellWidth),
    y: Math.ceil(box.y + 18 + cellHeight / 2),
    width: Math.floor(5 * cellWidth),
    height: Math.floor(2 * cellHeight),
  };
  await page.mouse.move(box.x + 18 + 5 * cellWidth, box.y + 18 + 1.5 * cellHeight);
  const original = await page.screenshot({clip});
  // The pointer stays still: a modifier key alone must invalidate the decoration.
  await page.keyboard.down('Control');
  await expect.poll(async () => (await page.screenshot({clip})).equals(original)).toBe(false);
  await page.keyboard.up('Control');
  await expect.poll(async () => (await page.screenshot({clip})).equals(original)).toBe(true);
  await page.keyboard.down('Control');
  await expect.poll(async () => (await page.screenshot({clip})).equals(original)).toBe(false);
  await page.mouse.move(1, 1);
  await expect.poll(async () => (await page.screenshot({clip})).equals(original)).toBe(true);
  await page.keyboard.up('Control');
});

test('copy on select toggle copies on release and keeps selection active', async ({page}, testInfo) => {
  await clickChrome(page, /^Clear$/);
  await expect(screen(page)).toHaveAttribute('aria-label', /^[^\n]*[#\$]\s*$/);
  await command(page, 'echo copy_target');
  await expect(screen(page)).toHaveAttribute('aria-label', /\ncopy_target\n/);

  await page.evaluate(() => {
    globalThis.clipboardWrites = [];
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: {
        writeText: text => {
          globalThis.clipboardWrites.push(text);
          return Promise.resolve();
        },
        readText: () => Promise.resolve(''),
      },
    });
  });

  const toggle = page.getByRole('switch', {name: 'Copy on select', exact: true});
  await expect(toggle).toBeVisible();
  await expect(toggle).not.toBeChecked();
  const copiedFeedback = page.getByText('Copied to clipboard', {exact: true});

  const box = await screen(page).boundingBox();
  const dimensions = (await size(page).textContent()).match(/(\d+)\s*×\s*(\d+)/);
  const cellWidth = (box.width - 36) / Number(dimensions[1]);
  const cellHeight = (box.height - 36) / Number(dimensions[2]);
  const startX = box.x + 18 + 0.5 * cellWidth;
  const endX = box.x + 18 + 10.5 * cellWidth;
  const rowY = box.y + 18 + 1.5 * cellHeight;

  // With Copy on select disabled, dragging does not write to the clipboard.
  await page.mouse.move(startX, rowY);
  await page.mouse.down();
  await page.mouse.move(endX, rowY, {steps: 5});
  await page.mouse.up();
  expect(await page.evaluate(() => globalThis.clipboardWrites)).toEqual([]);
  await expect(copiedFeedback).toBeHidden();

  // Clear previous selection by clicking empty space.
  await page.mouse.click(box.x + 18 + 20 * cellWidth, rowY);

  await toggle.dispatchEvent('click');
  await expect(toggle).toBeChecked();

  // Drag across copy_target: must copy only after mouse release.
  await page.mouse.move(startX, rowY);
  await page.mouse.down();
  await page.mouse.move(endX, rowY, {steps: 5});
  expect(await page.evaluate(() => globalThis.clipboardWrites)).toEqual([]);
  await page.mouse.up();
  await expect.poll(() => page.evaluate(() => globalThis.clipboardWrites)).toEqual(['copy_target']);
  await expect(copiedFeedback).toBeVisible();
  await page.screenshot({path: testInfo.outputPath('copy-on-select-desktop.png')});

  // Double-click word selection also copies on release.
  await page.mouse.click(box.x + 18 + 2 * cellWidth, rowY, {clickCount: 2});
  await expect.poll(() => page.evaluate(() => globalThis.clipboardWrites)).toEqual(['copy_target', 'copy_target']);

  // Verify compact layout wraps/aligns cleanly with the toggle visible.
  await page.setViewportSize({width: 412, height: 850});
  await expect(toggle).toBeVisible();
  await page.screenshot({path: testInfo.outputPath('copy-on-select-compact.png')});

  // Restore desktop viewport and verify selection stayed active via the context menu.
  await page.setViewportSize({width: 1280, height: 900});
  await expect(toggle).toBeVisible();
  await page.mouse.click(box.x + 18 + 5 * cellWidth, rowY, {button: 'right'});
  const copyMenuItem = page.getByText('Copy', {exact: true});
  await expect(copyMenuItem).toBeVisible();
  const copyBox = await copyMenuItem.boundingBox();
  await page.mouse.click(copyBox.x + copyBox.width / 2, copyBox.y + copyBox.height / 2);
  await expect.poll(() => page.evaluate(() => globalThis.clipboardWrites)).toEqual([
    'copy_target',
    'copy_target',
    'copy_target',
  ]);
});

test('context menu copy shows copied feedback', async ({page}, testInfo) => {
  await clickChrome(page, /^Clear$/);
  await expect(screen(page)).toHaveAttribute('aria-label', /^[^\n]*[#\$]\s*$/);
  await command(page, 'echo explicit_copy');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nexplicit_copy\n/);

  await page.evaluate(() => {
    globalThis.clipboardWrites = [];
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: {
        writeText: text => {
          globalThis.clipboardWrites.push(text);
          return Promise.resolve();
        },
        readText: () => Promise.resolve(''),
      },
    });
  });

  const copiedFeedback = page.getByText('Copied to clipboard', {exact: true});
  const box = await screen(page).boundingBox();
  const dimensions = (await size(page).textContent()).match(/(\d+)\s*×\s*(\d+)/);
  const cellWidth = (box.width - 36) / Number(dimensions[1]);
  const cellHeight = (box.height - 36) / Number(dimensions[2]);
  const startX = box.x + 18 + 0.5 * cellWidth;
  const endX = box.x + 18 + 12.5 * cellWidth;
  const rowY = box.y + 18 + 1.5 * cellHeight;

  await page.mouse.move(startX, rowY);
  await page.mouse.down();
  await page.mouse.move(endX, rowY, {steps: 5});
  await page.mouse.up();
  expect(await page.evaluate(() => globalThis.clipboardWrites)).toEqual([]);
  await expect(copiedFeedback).toBeHidden();

  const viewport = page.viewportSize();
  const snackbarClip = {
    x: Math.floor(viewport.width / 2 - 200),
    y: viewport.height - 96,
    width: 400,
    height: 96,
  };
  const beforeCopy = await page.screenshot({clip: snackbarClip});

  await page.mouse.click(box.x + 18 + 5 * cellWidth, rowY, {button: 'right'});
  const copyMenuItem = page.getByText('Copy', {exact: true});
  await expect(copyMenuItem).toBeVisible();
  const copyBox = await copyMenuItem.boundingBox();
  await page.mouse.click(copyBox.x + copyBox.width / 2, copyBox.y + copyBox.height / 2);
  await expect.poll(() => page.evaluate(() => globalThis.clipboardWrites)).toEqual(['explicit_copy']);
  // Compose Web's closed DropdownMenu popup keeps the DOM a11y tree on its items while the Snackbar renders on canvas.
  await expect.poll(async () => (await page.screenshot({clip: snackbarClip})).equals(beforeCopy)).toBe(false);
  await page.screenshot({path: testInfo.outputPath('copy-feedback.png')});
});

test('shell exit shows restart banner and license notice is accessible', async ({page, request}) => {
  await expect(chromeButton(page, /Licenses \(GPL-2\.0 \/ MIT\)/)).toBeVisible();
  const licenseResp = await request.get(new URL('licenses/THIRD-PARTY.md', page.url()).href);
  expect(licenseResp.status()).toBe(200);
  expect(await licenseResp.text()).toContain('Linux');
  const vimLicenseResp = await request.get(new URL('licenses/LICENSE-vim', page.url()).href);
  expect(vimLicenseResp.status()).toBe(200);
  expect(await vimLicenseResp.text()).toContain('VIM LICENSE');

  await command(page, 'exit');
  await expect(page.getByText('Shell exited with status 0', {exact: true})).toBeVisible();
  await clickChrome(page, /^Restart$/);
  await expect(page.getByText('Shell exited with status 0', {exact: true})).toBeHidden();
  await expect(screen(page)).toHaveAttribute('aria-label', PROMPT_RE);
  await focusTerminal(page);
  await command(page, 'echo restarted');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nrestarted\n/);
});

test('sample filesystem and Vim editor work interactively', async ({page}, testInfo) => {
  await expect(screen(page)).toHaveAttribute('aria-label', /libghostty-cmp.*Vim/);
  await command(page, 'echo $TERM');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nxterm-ghostty\n/);

  await command(page, 'ls');
  await expect(screen(page)).toHaveAttribute('aria-label', /README\.md/);
  await expect(screen(page)).toHaveAttribute('aria-label', /examples/);
  await expect(screen(page)).toHaveAttribute('aria-label', /scripts/);

  await command(page, 'vim --version | head -n 5');
  await expect(screen(page)).toHaveAttribute('aria-label', /VIM - Vi IMproved/);

  await command(page, 'vim README.md');
  await expect(screen(page)).toHaveAttribute('aria-label', /Welcome to libghostty-cmp/);
  expect(await screen(page).getAttribute('aria-label')).not.toContain('Error detected');
  await page.keyboard.type(':q');
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', PROMPT_RE);

  await command(page, 'vim examples/hello.kt');
  await expect(screen(page)).toHaveAttribute('aria-label', /fun TerminalScreen/);
  expect(await screen(page).getAttribute('aria-label')).not.toContain('Error detected');
  await page.screenshot({path: testInfo.outputPath('vim-hello-kt.png')});
  await page.keyboard.type(':q');
  await page.keyboard.press('Enter');
  await expect(screen(page)).toHaveAttribute('aria-label', PROMPT_RE);
  await command(page, 'echo after-vim');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nafter-vim\n/);
});

test('mouse wheel scrolls by a few rows instead of jumping to top or bottom', async ({page}) => {
  await command(page, 'seq 1 120 | sed "s/^/LINE_/"');
  await expect(screen(page)).toHaveAttribute('aria-label', /\nLINE_120\n/);

  const box = await screen(page).boundingBox();
  expect(box).not.toBeNull();
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);

  await page.mouse.wheel(0, -100);
  await expect.poll(async () => await screen(page).getAttribute('aria-label')).not.toContain('\nLINE_120\n');
  const afterUp = await screen(page).getAttribute('aria-label');
  expect(afterUp).not.toContain('\nLINE_1\n');
  expect(afterUp).toMatch(/\nLINE_11\d\n/);

  await page.mouse.wheel(0, 100);
  await expect(screen(page)).toHaveAttribute('aria-label', /\nLINE_120\n/);
});

if (process.env.GHOSTTY_PERF === '1') {
  test('report frame intervals while scrolling dense terminal output', async ({page}, testInfo) => {
    test.setTimeout(120000);
    await command(page, 'seq 1 3000 | sed "s/^/build 0123456789 abcdefghijklmnopqrstuvwxyz LINE_/"');
    await expect(screen(page)).toHaveAttribute('aria-label', /LINE_3000\n/);
    const box = await screen(page).boundingBox();
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
    const rounds = [];
    for (let round = 0; round < 6; round++) {
      await page.evaluate(() => {
        const times = [];
        const tick = t => {
          times.push(t);
          id = requestAnimationFrame(tick);
        };
        let id = requestAnimationFrame(tick);
        window.finishScrollSample = () => {
          cancelAnimationFrame(id);
          return times.slice(1).map((t, i) => t - times[i]);
        };
      });
      for (let i = 0; i < 32; i++) await page.mouse.wheel(0, -100);
      const intervals = await page.evaluate(() => window.finishScrollSample());
      await expect(screen(page)).not.toHaveAttribute('aria-label', /LINE_3000\n/);
      if (round > 0) {
        expect(intervals.length).toBeGreaterThan(0);
        rounds.push(intervals);
      }
      for (let i = 0; i < 35; i++) await page.mouse.wheel(0, 100);
      await expect(screen(page)).toHaveAttribute('aria-label', /LINE_3000\n/);
    }
    await writeFile(testInfo.outputPath('scroll-intervals-ms.json'), JSON.stringify(rounds));
    await page.screenshot({path: testInfo.outputPath('scroll-end.png')});
  });
}
