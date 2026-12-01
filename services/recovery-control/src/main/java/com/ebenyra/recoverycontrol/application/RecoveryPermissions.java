package com.ebenyra.recoverycontrol.application;

/** The permissions of the control plane. */
public final class RecoveryPermissions {

    public static final String TRUST = "recovery-control:trust";
    public static final String BACKUP_REGISTER = "recovery-control:backup-register";
    public static final String BACKUP_VERIFY = "recovery-control:backup-verify";
    public static final String INITIATE = "recovery-control:initiate";
    public static final String OPERATE = "recovery-control:operate";
    public static final String READ = "recovery-control:read";
    public static final String LEASE = "recovery-control:lease";
    public static final String EVIDENCE = "recovery-control:evidence";
    public static final String APPROVAL_SUBMIT = "recovery-control:approval-submit";
    public static final String REVOKE = "recovery-control:revoke";

    private RecoveryPermissions() {}
}
