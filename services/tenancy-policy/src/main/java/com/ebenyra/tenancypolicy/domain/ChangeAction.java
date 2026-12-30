package com.ebenyra.tenancypolicy.domain;

/** The changes that take two people, with the permission that the requester needs. */
public enum ChangeAction {
    TENANT_REACTIVATION("tenancy:tenant.write"),
    TENANT_CLOSURE("tenancy:tenant.write"),
    OPERATOR_REACTIVATION("tenancy:org.write"),
    BOOK_OPERATOR("tenancy:org.write"),
    BOOK_JURISDICTION("tenancy:book.configure"),
    BOOK_PRODUCTS("tenancy:book.configure"),
    BOOK_REALM("tenancy:book.configure"),
    BOOK_ACTIVATION("tenancy:book.activate"),
    BOOK_CLOSURE("tenancy:book.activate"),
    DOMAIN_RELEASE("tenancy:domain.write"),
    POLICY_PUBLICATION("tenancy:policy.write");

    private final String permission;

    ChangeAction(String permission) {
        this.permission = permission;
    }

    public String permission() {
        return permission;
    }
}
