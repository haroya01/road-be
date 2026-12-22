const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const { chromium } = require(require.resolve('playwright-core', { paths: [process.env.BROWSER_DIR] }));

const origin = `https://admin.${process.env.DOMAIN}`;
const host = new URL(origin).host;

function approval() {
  const id = crypto.randomUUID();
  const secret = crypto.randomBytes(32).toString('base64url');
  const digest = crypto.createHash('sha256').update(secret).digest('hex');
  const file = `${process.env.STATE}/approvals/${id}`;
  fs.writeFileSync(file, `INITIAL ${Math.floor(Date.now() / 1000)} ${digest}`);
  fs.chmodSync(file, 0o666);
  return `${id}.${secret}`;
}

async function main() {
  const browser = await chromium.launch({
    channel: process.env.BROWSER_CHANNEL,
    args: [
      '--ignore-certificate-errors',
      `--host-resolver-rules=MAP ${host}:443 ${process.env.PUBLIC_PORT}, MAP ${host}:8443 ${process.env.INTERNAL_PORT}`,
    ],
  });
  try {
    const context = await browser.newContext({ ignoreHTTPSErrors: true });
    context.setDefaultTimeout(20_000);
    const page = await context.newPage();
    page.on('response', r => {
      if (r.request().method() === 'POST') console.log(r.status(), new URL(r.url()).pathname);
    });
    const devtools = await context.newCDPSession(page);
    await devtools.send('WebAuthn.enable');
    await devtools.send('WebAuthn.addVirtualAuthenticator', {
      options: {
        protocol: 'ctap2',
        transport: 'internal',
        hasResidentKey: true,
        hasUserVerification: true,
        isUserVerified: true,
        automaticPresenceSimulation: true,
      },
    });
    const submit = button => Promise.all([page.waitForEvent('framenavigated'), button.click()]);

    await page.goto(`${origin}:8443/enroll`);
    await page.fill('input[name=approval]', approval());
    await submit(page.locator('button[value=INITIAL]'));
    await page.click('[data-passkey="/enroll/register"]');
    await page.click('[data-passkey="/enroll/confirm"]');
    await page.waitForSelector('[data-passkey]', { state: 'detached' });

    await page.goto(`${origin}/admin/login`);
    await page.click('[data-passkey]');
    await page.waitForURL(`${origin}/admin/stats`);
    await submit(page.locator('nav a', { hasText: '시각표' }));
    assert.equal(page.url(), `${origin}/admin/timetables`);

    await page.goto(`${origin}/admin/people?nickname=smoke`);
    await submit(page.locator('main a', { hasText: 'smoke' }).first());
    await page.click('form[action$="/survey"] button');
    await page.waitForSelector('form[action$="/survey"] input[value="DISMISS"]', { state: 'attached' });

    await submit(page.locator('form[action="/admin/logout"] button'));
    assert.equal(page.url(), `${origin}/admin/login`);
  } finally {
    await browser.close();
  }
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
