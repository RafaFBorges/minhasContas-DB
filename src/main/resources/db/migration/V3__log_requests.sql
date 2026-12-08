-- Pedidos de logs do intra, repetidos aqui só para a API saber o que está pendente para cada usuário (o intra guarda o pedido
-- completo e a auditoria no banco dele). request_id é o id que o intra deu ao pedido
create table log_requests (
  request_id uuid not null,
  user_id bigint not null,
  from_date date not null,
  to_date date not null,
  created_at timestamp(6) with time zone not null,
  expires_at timestamp(6) with time zone not null,
  completed_at timestamp(6) with time zone,
  primary key (request_id),
  constraint fk_log_requests_user foreign key (user_id) references users (id) on delete cascade,
  constraint ck_log_requests_period check (from_date <= to_date)
);
-- A consulta do cliente: pendentes (não concluídos) do usuário
create index idx_log_requests_pending on log_requests (user_id, created_at) where completed_at is null;
-- A limpeza periódica filtra por expires_at
create index idx_log_requests_expires_at on log_requests (expires_at);
