-- Videos in every state, to test the pages without AWS. Only for the database of compose.yaml:
--   docker compose run --rm test-data        (docs/setup.md section 3)
-- Running it again replaces its own videos and touches no other one.
--
-- Every video reserves 0 seconds, like those of an admin, so it uses no upload slot and no processing time.
-- Dates are relative to now, because the cleanup job changes old unfinished videos. Line breaks are written as \n,
-- because Git can change the real ones on Windows.

\set ON_ERROR_STOP on
\set QUIET on
SET client_encoding = 'UTF8';

BEGIN;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid <> 'local-test-data') THEN
        RAISE EXCEPTION 'Nobody has signed in yet. Sign in on http://localhost:5173 and run this again.';
    END IF;
END $$;

-- The admin page can block this user, so it goes back to its first state
INSERT INTO users (firebase_uid, display_name)
VALUES ('local-test-data', 'Ana de Prueba')
ON CONFLICT (firebase_uid) DO UPDATE
    SET display_name = EXCLUDED.display_name, avatar_url = NULL, can_upload = true, upload_slots_used = 0;

DELETE FROM events
 WHERE video_id BETWEEN '5eed0000-0000-4000-8000-000000000000' AND '5eed0000-0000-4000-8000-ffffffffffff';
DELETE FROM videos
 WHERE id BETWEEN '5eed0000-0000-4000-8000-000000000000' AND '5eed0000-0000-4000-8000-ffffffffffff';

WITH owners AS (
    -- The newest account: the database does not store when each one last signed in
    SELECT true AS mine, (SELECT id FROM users WHERE firebase_uid <> 'local-test-data'
                           ORDER BY created_at DESC, id DESC LIMIT 1) AS id
    UNION ALL
    SELECT false, id FROM users WHERE firebase_uid = 'local-test-data'
),
data (n, mine, title, description, status, failure, moderation, seconds, views, age) AS (
    VALUES
    -- Public, with the cases that can break a page
    (1, true, 'Recién publicado', '', 'READY', NULL, 'APPROVED', 5, 0, interval '8 minutes'),
    (2, false, 'Una sola vista', 'Descripción corta.', 'READY', NULL, 'APPROVED', 59, 1, interval '1 hour'),
    (3, true, left(repeat('Un título muy largo que llega al máximo permitido ', 3), 99) || '.',
        left(repeat('Una descripción que llega al máximo permitido. ', 50), 1999) || '.',
        'READY', NULL, 'APPROVED', 612, 1234, interval '5 hours'),
    (4, false, left(repeat('Títulosinespacios', 6), 100), '', 'READY', NULL, 'APPROVED', 900, 98765,
        interval '1 day'),
    (5, true, 'Texto con <b>etiquetas</b> & "comillas"',
        E'Primera línea\nSegunda línea\n\n<script>alert("no debe ejecutarse")</script>\n<b>No debe verse en negritas</b>',
        'READY', NULL, 'APPROVED', 75, 42, interval '3 days'),
    (6, false, 'Más de una hora', '', 'READY', NULL, 'APPROVED', 3725, 1234567, interval '10 days'),
    (7, true, 'Hace meses', '', 'READY', NULL, 'APPROVED', 300, 310, interval '4 months'),
    (8, false, 'Hace más de un año', '', 'READY', NULL, 'APPROVED', 240, 5000, interval '14 months'),

    -- Not public
    (31, true, 'Subida sin terminar', '', 'UPLOADING', NULL, 'PENDING', NULL, 0, interval '5 minutes'),
    -- Past the retry window of 1 h, and before the cleanup job, which acts after 2 h 10 min
    (32, true, 'Subida sin terminar, ya sin reintento', '', 'UPLOADING', NULL, 'PENDING', NULL, 0,
        interval '70 minutes'),
    (33, true, 'Procesando', '', 'PROCESSING', NULL, 'PENDING', NULL, 0, interval '10 minutes'),
    (34, false, 'Procesando, de otra persona', '', 'PROCESSING', NULL, 'PENDING', NULL, 0, interval '12 minutes'),
    (35, true, 'En revisión', '', 'READY', NULL, 'PENDING', 125, 0, interval '20 minutes'),
    (36, true, 'En revisión desde ayer', E'Con dos\nlíneas', 'READY', NULL, 'PENDING', 480, 0, interval '26 hours'),
    (37, false, 'En revisión, de otra persona', '', 'READY', NULL, 'PENDING', 90, 0, interval '30 minutes'),
    (38, false, 'En revisión desde hace días, de otra persona', '', 'READY', NULL, 'PENDING', 700, 0,
        interval '4 days'),
    (39, true, 'Rechazado', '', 'READY', NULL, 'REJECTED', 200, 0, interval '6 days'),
    (40, false, 'Rechazado, de otra persona', '', 'READY', NULL, 'REJECTED', 333, 0, interval '7 days'),
    (41, true, 'Falló: la subida no se completó', '', 'FAILED', 'UPLOAD_EXPIRED', 'PENDING', NULL, 0,
        interval '2 days'),
    (42, true, 'Falló: demasiado largo', '', 'FAILED', 'TOO_LONG', 'PENDING', NULL, 0, interval '3 days 1 hour'),
    (43, true, 'Falló: no es un video', '', 'FAILED', 'INVALID_VIDEO', 'PENDING', NULL, 0, interval '3 days 2 hours'),
    (44, true, 'Falló: error al convertir', '', 'FAILED', 'TRANSCODE_FAILED', 'PENDING', NULL, 0,
        interval '3 days 3 hours'),
    (45, true, 'Falló: atascado', '', 'FAILED', 'STUCK', 'PENDING', NULL, 0, interval '3 days 4 hours')

    UNION ALL
    -- More public videos, so that the home page needs a second page
    SELECT n, n <= 20, 'Video público ' || n, 'Descripción del video ' || n || '.', 'READY', NULL, 'APPROVED',
           n * 37, n * n * 3, n * interval '30 hours'
      FROM generate_series(9, 30) AS n
)
INSERT INTO videos (id, owner_id, title, description, status, failure_reason, moderation_status, duration_seconds,
                    view_count, reserved_seconds, reserved_on, charged_seconds, created_at, processing_started_at,
                    ready_at)
SELECT ('5eed0000-0000-4000-8000-' || lpad(n::text, 12, '0'))::uuid, owners.id, title, description, status, failure,
       moderation, seconds, views, 0, ((now() - age) AT TIME ZONE 'UTC')::date,
       CASE WHEN status IN ('READY', 'FAILED') THEN 0 END,
       now() - age,
       CASE WHEN status IN ('PROCESSING', 'READY') OR failure IN ('TRANSCODE_FAILED', 'STUCK')
            THEN now() - age + interval '1 minute' END,
       CASE WHEN status = 'READY' THEN now() - age + interval '5 minutes' END
  FROM data JOIN owners USING (mine);

COMMIT;

SELECT u.display_name AS owner, v.status, v.moderation_status, count(*) AS videos
  FROM videos v JOIN users u ON u.id = v.owner_id
 WHERE v.id BETWEEN '5eed0000-0000-4000-8000-000000000000' AND '5eed0000-0000-4000-8000-ffffffffffff'
 GROUP BY 1, 2, 3
 ORDER BY 1, 2, 3;
