-- Índices para as agregações dos dashboards (feitas no SQL desde a delegação nº 24).
-- O Postgres não cria índice para chave estrangeira sozinho.

-- Filtro de período (from/to) dos dashboards e do GET /api/games.
create index ix_games_date on games (date);

-- Junção partida → resultados: com um período curto, o plano parte das partidas do
-- período (ix_games_date) e busca os resultados de cada uma por aqui.
create index ix_game_results_game_id on game_results (game_id);

-- GET /dashboard/ranking/{playerId}: totais e facções de um único jogador.
create index ix_game_results_player_id on game_results (player_id);
