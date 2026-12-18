-- 공개 샘플용 합성 데이터. 원본 Java 통합 테스트와는 별도다.
BEGIN;
CREATE SCHEMA memory_worker_check;
SET LOCAL search_path TO memory_worker_check, public;

CREATE TABLE users (id bigint PRIMARY KEY);
CREATE TABLE utterances (
    id bigint PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES users(id),
    book_id bigint NOT NULL,
    speaker text NOT NULL,
    created_at timestamptz NOT NULL,
    content text NOT NULL
);

\ir ../samples/memory-worker/input-identity.sql

INSERT INTO users VALUES (1);
INSERT INTO utterances VALUES
    (101, 1, 10, 'USER', '2026-11-22 00:00:00+00', '나는 추리소설을 좋아해.'),
    (102, 1, 10, 'USER', '2026-11-22 00:00:00+00', '나는 추리소설을 좋아해.');

DO $$
DECLARE
    baseline text;
    changed_count integer;
BEGIN
    baseline := user_memory_source_hash(1, 10, 'USER', '2026-11-22 00:00:00+00', '나는 추리소설을 좋아해.');
    -- UTF-8 직렬화와 SHA-256을 독립적으로 계산한 고정값.
    IF baseline <> '7e9dbb9c4d5a5fde8107a77c42ed4cd631ce1cc40717f67daa15d242c421bf4a' THEN
        RAISE EXCEPTION 'Unexpected SHA-256 serialization';
    END IF;
    IF baseline <> user_memory_source_hash(1, 10, 'USER', '2026-11-22 09:00:00+09', '나는 추리소설을 좋아해.') THEN
        RAISE EXCEPTION 'Equivalent instants produced different hashes';
    END IF;

    SELECT count(DISTINCT hash) INTO changed_count FROM (VALUES
        (baseline),
        (user_memory_source_hash(2, 10, 'USER', '2026-11-22 00:00:00+00', '나는 추리소설을 좋아해.')),
        (user_memory_source_hash(1, 11, 'USER', '2026-11-22 00:00:00+00', '나는 추리소설을 좋아해.')),
        (user_memory_source_hash(1, 10, 'PARTNER', '2026-11-22 00:00:00+00', '나는 추리소설을 좋아해.')),
        (user_memory_source_hash(1, 10, 'USER', '2026-11-22 00:00:00.000001+00', '나는 추리소설을 좋아해.')),
        (user_memory_source_hash(1, 10, 'USER', '2026-11-22 00:00:00+00', '나는 추리소설을 좋아해. '))
    ) AS cases(hash);
    IF changed_count <> 6 THEN
        RAISE EXCEPTION 'A source field change was not detected';
    END IF;
END $$;

INSERT INTO user_memory_inputs(user_id, utterance_id, source_hash)
SELECT user_id, id, user_memory_source_hash(user_id, book_id, speaker, created_at, content)
FROM utterances
ON CONFLICT (utterance_id, source_hash) DO NOTHING;

DO $$
DECLARE
    inserted integer;
    rejected boolean := false;
BEGIN
    INSERT INTO user_memory_inputs(user_id, utterance_id, source_hash)
    SELECT user_id, id, user_memory_source_hash(user_id, book_id, speaker, created_at, content)
    FROM utterances
    ON CONFLICT (utterance_id, source_hash) DO NOTHING;
    GET DIAGNOSTICS inserted = ROW_COUNT;
    IF inserted <> 0 OR (SELECT count(*) FROM user_memory_inputs) <> 2 THEN
        RAISE EXCEPTION 'Repeated discovery duplicated work';
    END IF;
    IF (SELECT count(DISTINCT source_hash) FROM user_memory_inputs) <> 1 THEN
        RAISE EXCEPTION 'Source ID unexpectedly affected the hash';
    END IF;
    BEGIN
        INSERT INTO user_memory_inputs(user_id, utterance_id, source_hash)
        SELECT user_id, utterance_id, source_hash FROM user_memory_inputs WHERE utterance_id = 101;
    EXCEPTION WHEN unique_violation THEN
        rejected := true;
    END;
    IF NOT rejected THEN
        RAISE EXCEPTION 'Database constraint accepted duplicate input';
    END IF;
END $$;

-- 원문 변경을 주입하는 테스트다. 앱의 메시지 수정 기능은 없다.
UPDATE utterances SET content = '요즘은 에세이를 더 좋아해.' WHERE id = 101;
INSERT INTO user_memory_inputs(user_id, utterance_id, source_hash)
SELECT user_id, id, user_memory_source_hash(user_id, book_id, speaker, created_at, content)
FROM utterances WHERE id = 101
ON CONFLICT (utterance_id, source_hash) DO NOTHING;

DO $$ BEGIN
    IF (SELECT count(*) FROM user_memory_inputs WHERE utterance_id = 101) <> 2 THEN
        RAISE EXCEPTION 'Changed source could not be registered again';
    END IF;
    IF (SELECT count(*) FROM user_memory_inputs WHERE utterance_id = 102) <> 1 THEN
        RAISE EXCEPTION 'Independent source was affected';
    END IF;
END $$;

ROLLBACK;
