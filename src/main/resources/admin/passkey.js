const csrf = document.querySelector('meta[name="csrf"]').content;
const statusLine = document.querySelector('[role="status"]');

async function post(path, body) {
  const response = await fetch(path, {
    method: 'POST',
    credentials: 'same-origin',
    redirect: 'error',
    headers: {'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf},
    body: JSON.stringify(body)
  });
  if (!response.ok) throw new Error(String(response.status));
  return response;
}

async function authenticate(button) {
  const path = button.dataset.passkey;
  const create = path === '/enroll/register';
  let target = {};
  if (path === '/admin/reauth') {
    if (!button.form.reportValidity()) return;
    const fields = new FormData(button.form);
    target = {
      caseNumber: button.form.getAttribute('action').split('/').at(-2),
      version: fields.get('version'),
      action: fields.get('action'),
      reason: fields.get('reason')
    };
  }
  const options = await (await post(path + '/options', target)).json();
  const credential = create
    ? await navigator.credentials.create({publicKey: PublicKeyCredential.parseCreationOptionsFromJSON(options)})
    : await navigator.credentials.get({publicKey: PublicKeyCredential.parseRequestOptionsFromJSON(options)});
  await post(path + '/verify', credential.toJSON());
  if (create) {
    button.dataset.passkey = '/enroll/confirm';
    button.textContent = '새 패스키 확인';
    statusLine.textContent = '방금 만든 패스키를 선택하세요.';
  } else if (path === '/enroll/confirm') {
    button.remove();
    statusLine.textContent = '등록했습니다. 터널을 닫고 공개 주소에서 로그인하세요.';
  } else if (path === '/admin/reauth') {
    button.form.requestSubmit();
  } else {
    location.replace('/admin/stats');
  }
}

for (const button of document.querySelectorAll('[data-passkey]')) {
  button.addEventListener('click', async event => {
    event.preventDefault();
    button.disabled = true;
    statusLine.textContent = '';
    try {
      await authenticate(button);
    } catch (error) {
      statusLine.textContent = error.message === '429'
        ? '요청이 많습니다. 1분 뒤 다시 시도하세요.'
        : '패스키를 확인하지 못했습니다. 다시 시도하거나 화면을 새로고침하세요.';
    } finally {
      button.disabled = false;
    }
  });
}
