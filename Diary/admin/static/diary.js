document.addEventListener("submit", (event) => {
  const warning = event.submitter?.dataset.confirm;
  if (warning && !window.confirm(warning)) event.preventDefault();
});

const messages = document.querySelector("[data-message-list]");
if (messages) {
  let refreshing = false;
  const refresh = async () => {
    if (refreshing || document.hidden) return;
    refreshing = true;
    try {
      const response = await fetch(window.location.href);
      if (!response.ok) return;
      const page = new DOMParser().parseFromString(await response.text(), "text/html");
      const newer = page.querySelector("[data-message-list]");
      if (!newer) return;
      if (newer.innerHTML !== messages.innerHTML) messages.replaceChildren(...newer.childNodes);
    } catch {
      // The next refresh retries after a connection failure.
    } finally {
      refreshing = false;
    }
  };
  window.setInterval(refresh, 8000);
  document.addEventListener("visibilitychange", refresh);
}
