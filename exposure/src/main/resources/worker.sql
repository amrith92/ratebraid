-- Optional role template. Create rb_worker as a non-owner, with no other inherited rights.
GRANT SELECT ON rb_book, rb_budget, rb_request, rb_charge TO rb_worker;
GRANT UPDATE (lock_marker) ON rb_book TO rb_worker;
GRANT UPDATE (held, spent) ON rb_budget TO rb_worker;
GRANT INSERT ON rb_request, rb_charge TO rb_worker;
GRANT UPDATE (outcome) ON rb_request TO rb_worker;
GRANT UPDATE (actual) ON rb_charge TO rb_worker;
