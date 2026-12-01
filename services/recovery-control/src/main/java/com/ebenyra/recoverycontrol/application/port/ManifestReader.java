package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.BackupManifest;

/** Reads the encoding of a backup manifest. Only the canonical encoding is accepted. */
public interface ManifestReader {

    BackupManifest read(byte[] bytes);
}
