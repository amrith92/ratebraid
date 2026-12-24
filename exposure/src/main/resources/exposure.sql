-- Apply once as schema owner. Use a private schema and a trusted search_path.
CREATE TABLE rb_book (
    book_id varchar(128) PRIMARY KEY,
    owner_id varchar(128) NOT NULL,
    generation bigint NOT NULL CHECK (generation > 0),
    lock_marker integer NOT NULL DEFAULT 0 CHECK (lock_marker = 0)
);

CREATE TABLE rb_budget (
    book_id varchar(128) REFERENCES rb_book,
    budget_id varchar(128),
    unit varchar(128) NOT NULL,
    renewable boolean NOT NULL,
    authorized bigint NOT NULL CHECK (authorized >= 0),
    held bigint NOT NULL DEFAULT 0 CHECK (held >= 0),
    spent bigint NOT NULL DEFAULT 0 CHECK (spent >= 0),
    PRIMARY KEY (book_id, budget_id),
    CHECK (held <= authorized - spent)
);

CREATE TABLE rb_grant (
    book_id varchar(128),
    grant_id varchar(128),
    budget_id varchar(128) NOT NULL,
    unit varchar(128) NOT NULL,
    amount bigint NOT NULL CHECK (amount > 0),
    PRIMARY KEY (book_id, grant_id),
    FOREIGN KEY (book_id, budget_id) REFERENCES rb_budget
);

CREATE TABLE rb_request (
    book_id varchar(128) REFERENCES rb_book,
    request_id varchar(128),
    binding varchar(128) NOT NULL,
    outcome varchar(16) NOT NULL CHECK (outcome IN ('HELD', 'DECLINED', 'COMMITTED', 'RELEASED')),
    PRIMARY KEY (book_id, request_id)
);

CREATE TABLE rb_charge (
    book_id varchar(128),
    request_id varchar(128),
    budget_id varchar(128),
    unit varchar(128) NOT NULL,
    amount bigint NOT NULL CHECK (amount > 0),
    actual bigint CHECK (actual >= 0 AND actual <= amount),
    PRIMARY KEY (book_id, request_id, budget_id),
    FOREIGN KEY (book_id, request_id) REFERENCES rb_request,
    FOREIGN KEY (book_id, budget_id) REFERENCES rb_budget
);

CREATE TABLE rb_donation (
    destination integer PRIMARY KEY,
    last_round bigint NOT NULL CHECK (last_round > 0)
);
