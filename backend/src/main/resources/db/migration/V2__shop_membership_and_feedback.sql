create table shop_membership(account_id varchar(60) not null references account(id), tenant_id varchar(60) not null references tenant(id), shop_id varchar(60) not null references shop(id), role varchar(30) not null, primary key(account_id,shop_id));
insert into shop_membership(account_id,tenant_id,shop_id,role) select id,tenant_id,shop_id,role from account;
alter table feedback add column review_status varchar(30) not null default 'PENDING';
alter table feedback add column review_note varchar(1000);
create table evaluation_report(id varchar(60) primary key,tenant_id varchar(60) not null,shop_id varchar(60) not null,mode varchar(40) not null,release_id varchar(60),total integer not null,passed integer not null,results text not null,created_at bigint not null);
create table saved_reply(id varchar(60) primary key,tenant_id varchar(60) not null,shop_id varchar(60) not null,title varchar(100) not null,content varchar(2000) not null,created_at bigint not null);
