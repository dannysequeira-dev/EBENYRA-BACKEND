-- Review of C3 slice (c). A statement of both authority keys may finish an import that would otherwise wait.
ALTER TABLE bootstrap_use DROP CONSTRAINT bootstrap_use_purpose_check;
ALTER TABLE bootstrap_use ADD CONSTRAINT bootstrap_use_purpose_check
    CHECK (purpose IN ('BOOTSTRAP', 'REPLACEMENT', 'IMPORT_OVERRIDE'));

-- Platform policy and tenant reactivation take a requester and an approver. Neither authority was in a template.
INSERT INTO access_role (id, tenant_id, name, independent, system, grant_scopes)
VALUES ('00000000-0000-4000-8000-00000000a003', NULL, 'Platform Policy Author', false, true, 'PLATFORM'),
    ('00000000-0000-4000-8000-00000000a004', NULL, 'Platform Change Approver', false, true, 'PLATFORM');
INSERT INTO role_version (role_id, version, created_at)
VALUES ('00000000-0000-4000-8000-00000000a003', 1, now()), ('00000000-0000-4000-8000-00000000a004', 1, now());
INSERT INTO role_permission (role_id, version, permission, usable, delegable)
VALUES ('00000000-0000-4000-8000-00000000a003', 1, 'tenancy:policy.write', true, false),
    ('00000000-0000-4000-8000-00000000a004', 1, 'tenancy:change.approve', true, false);

-- The Platform Administrator gives both and uses neither.
ALTER TABLE role_permission DISABLE TRIGGER role_permission_sealed;
INSERT INTO role_permission (role_id, version, permission, usable, delegable)
VALUES ('00000000-0000-4000-8000-00000000a001', 1, 'tenancy:policy.write', false, true),
    ('00000000-0000-4000-8000-00000000a001', 1, 'tenancy:change.approve', false, true);
ALTER TABLE role_permission ENABLE TRIGGER role_permission_sealed;

ALTER TABLE role_version DISABLE TRIGGER role_version_guard;
UPDATE role_version SET published_at = created_at WHERE published_at IS NULL AND role_id IN
    ('00000000-0000-4000-8000-00000000a003', '00000000-0000-4000-8000-00000000a004');
ALTER TABLE role_version ENABLE TRIGGER role_version_guard;
