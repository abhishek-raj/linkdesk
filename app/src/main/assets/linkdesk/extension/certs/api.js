/* global ExtensionAPI, Cc, Ci */
"use strict";

// Runs in Gecko's parent process, as built-in (privileged) extensions' experiment APIs do.
// GeckoView's StorageController has no flag for certificate exceptions (only ClearFlags.ALL, which
// would clear everything), so this calls the certificate override service directly, as Gecko's
// own ClearDataService does.
this.linkdeskCerts = class extends ExtensionAPI {
  getAPI() {
    return {
      linkdeskCerts: {
        async clearExceptions() {
          Cc["@mozilla.org/security/certoverride;1"]
            .getService(Ci.nsICertOverrideService)
            .clearAllOverrides();
        },
      },
    };
  }
};
