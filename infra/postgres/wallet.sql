-- The wallet service's database, in a file of its own so that demo.sh can add it to a
-- database that was created before the wallet existed. Local development passwords only.
CREATE ROLE wallet_owner LOGIN PASSWORD 'wallet_owner';
CREATE ROLE wallet_app   LOGIN PASSWORD 'wallet_app';
CREATE DATABASE wallet OWNER wallet_owner;

REVOKE CONNECT ON DATABASE wallet FROM PUBLIC;
GRANT CONNECT ON DATABASE wallet TO wallet_app;
