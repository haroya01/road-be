const form = document.querySelector('[data-bundle]');
const statusLine = form.querySelector('[role="status"]');

form.addEventListener('submit', async event => {
  event.preventDefault();
  const button = form.querySelector('button');
  button.disabled = true;
  statusLine.textContent = '올리는 중입니다.';
  try {
    const response = await fetch(form.action, {
      method: 'POST',
      credentials: 'same-origin',
      redirect: 'error',
      headers: {'Content-Type': 'application/zip', 'X-CSRF-TOKEN': document.querySelector('meta[name="csrf"]').content},
      body: form.bundle.files[0]
    });
    if (response.ok) {
      location.reload();
      return;
    }
    const reason = response.status === 400 ? await response.text() : '';
    statusLine.textContent = response.status === 400
      ? '묶음에 잘못된 곳이 있어 올리지 않았습니다. ' + reason
      : response.status === 403
        ? '로그인이 끝났거나 묶음이 20MB보다 큽니다.'
        : '올리지 못했습니다. 잠시 뒤 다시 하세요.';
  } catch (error) {
    statusLine.textContent = '연결이 끊겼습니다. 다시 하세요.';
  } finally {
    button.disabled = false;
  }
});

for (const button of document.querySelectorAll('[data-all]')) {
  button.addEventListener('click', () => {
    const boxes = [...button.closest('form').querySelectorAll('[name="code"]')];
    const every = boxes.every(box => box.checked);
    for (const box of boxes) box.checked = !every;
  });
}
