"use strict";

// Carries the app's requests that need Gecko's privileged side, over the "linkdesk" native
// port: for now, clearing certificate exceptions (certs/api.js).
let retryDelay = 1000;

function connect() {
  const port = browser.runtime.connectNative("linkdesk");
  port.onMessage.addListener(async message => {
    retryDelay = 1000;
    if (!message || message.type !== "clearCertExceptions") return;
    let ok = true;
    try {
      await browser.linkdeskCerts.clearExceptions();
    } catch (e) {
      ok = false;
    }
    port.postMessage({ type: "certExceptionsCleared", id: message.id, ok });
  });
  port.onDisconnect.addListener(() => {
    setTimeout(connect, retryDelay);
    retryDelay = Math.min(retryDelay * 2, 60000);
  });
}

connect();
