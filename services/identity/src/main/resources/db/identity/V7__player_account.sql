-- C4: the permissions of S03. Restricting a player takes the permission of the class beside players:restrict, the hold
-- after a restore has a permission of its own that no role holds, and the workloads of S02 and S03 get the names of
-- what they ask each other.
INSERT INTO permission (name, audiences, scope_kinds, risk, states, two_person)
    SELECT 'players:restrict.' || class, audiences, scope_kinds, risk, states, two_person
    FROM permission, (VALUES ('commercial'), ('compliance'), ('protective')) AS classes (class)
    WHERE name = 'players:restrict';
INSERT INTO permission (name, audiences, scope_kinds, risk, states, two_person)
    SELECT 'players:recovery.release', audiences, scope_kinds, risk, states, two_person
    FROM permission WHERE name = 'players:release';
INSERT INTO permission (name, audiences, scope_kinds, risk, states, two_person)
    SELECT workload.name, p.audiences, p.scope_kinds, workload.risk, p.states, false
    FROM permission p, (VALUES
        ('identity:player-security.read', 'READ'),
        ('players:account.lookup', 'READ'),
        ('players:eligibility.read', 'READ'),
        ('players:subject-security.read', 'READ'),
        ('players:facts.read', 'READ'),
        ('players:witness.clear', 'SENSITIVE')) AS workload (name, risk)
    WHERE p.name = 'tenancy:directory.read';

-- A new version of each template that restricts or delegates. A grant that exists keeps the version that it names, so
-- its holder restricts nobody until it is granted again.
INSERT INTO role_version (role_id, version, created_at)
    SELECT id::uuid, 2, now() FROM (VALUES
        ('00000000-0000-4000-8000-00000000a010'), ('00000000-0000-4000-8000-00000000a011'),
        ('00000000-0000-4000-8000-00000000a012'), ('00000000-0000-4000-8000-00000000a01b'),
        ('00000000-0000-4000-8000-00000000a01c'), ('00000000-0000-4000-8000-00000000a01e'),
        ('00000000-0000-4000-8000-00000000a01f')) AS templates (id);

INSERT INTO role_permission (role_id, version, permission, usable, delegable)
    SELECT p.role_id, 2, p.permission, p.usable, p.delegable
    FROM role_permission p JOIN role_version v ON v.role_id = p.role_id AND v.version = 2
    WHERE p.version = 1;

INSERT INTO role_permission (role_id, version, permission, usable, delegable)
    SELECT ('00000000-0000-4000-8000-00000000' || added.code)::uuid, 2, 'players:restrict.' || added.class,
        added.usable, added.delegable
    FROM (VALUES
        ('a010', 'commercial', false, true),
        ('a010', 'compliance', false, true),
        ('a010', 'protective', false, true),
        ('a011', 'commercial', true, true),
        ('a011', 'compliance', false, true),
        ('a011', 'protective', false, true),
        ('a012', 'commercial', true, true),
        ('a012', 'compliance', false, true),
        ('a012', 'protective', false, true),
        ('a01b', 'compliance', true, false),
        ('a01c', 'protective', true, false),
        ('a01e', 'protective', true, false),
        ('a01f', 'protective', true, false)) AS added (code, class, usable, delegable);

ALTER TABLE role_version DISABLE TRIGGER role_version_guard;
UPDATE role_version SET published_at = created_at WHERE version = 2 AND published_at IS NULL AND role_id IN
    (SELECT role_id FROM role_permission WHERE permission LIKE 'players:restrict.%');
ALTER TABLE role_version ENABLE TRIGGER role_version_guard;
