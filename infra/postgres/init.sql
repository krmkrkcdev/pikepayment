-- One database per service. The owner runs migrations; the app user gets only
-- the rights that the migrations grant to it. Local development passwords only.
CREATE ROLE payments_owner LOGIN PASSWORD 'payments_owner';
CREATE ROLE payments_app   LOGIN PASSWORD 'payments_app';
CREATE DATABASE payments OWNER payments_owner;

CREATE ROLE ledger_owner LOGIN PASSWORD 'ledger_owner';
CREATE ROLE ledger_app   LOGIN PASSWORD 'ledger_app';
CREATE DATABASE ledger OWNER ledger_owner;

CREATE ROLE provider_owner LOGIN PASSWORD 'provider_owner';
CREATE ROLE provider_app   LOGIN PASSWORD 'provider_app';
CREATE DATABASE provider OWNER provider_owner;

-- PostgreSQL lets every role connect to every database by default.
REVOKE CONNECT ON DATABASE payments, ledger, provider FROM PUBLIC;
GRANT CONNECT ON DATABASE payments TO payments_app;
GRANT CONNECT ON DATABASE ledger   TO ledger_app;
GRANT CONNECT ON DATABASE provider TO provider_app;
