-- V49 발췌. users와 utterances 테이블은 원본 서비스가 제공한다.

CREATE FUNCTION user_memory_source_hash(
    p_user_id    BIGINT,
    p_book_id    BIGINT,
    p_speaker    TEXT,
    p_created_at TIMESTAMPTZ,
    p_content    TEXT
) RETURNS CHAR(64)
LANGUAGE sql STABLE STRICT AS
$$
SELECT encode(sha256(convert_to(
    'v1' || chr(31) || p_user_id::text
         || chr(31) || p_book_id::text
         || chr(31) || p_speaker
         || chr(31) || floor(extract(epoch FROM p_created_at) * 1000000)::bigint::text
         || chr(31) || char_length(p_content)::text || ':' || p_content,
    'UTF8')), 'hex')::char(64)
$$;

CREATE TABLE user_memory_inputs (
    id              BIGSERIAL    PRIMARY KEY,
    user_id         BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    utterance_id    BIGINT       NOT NULL REFERENCES utterances (id) ON DELETE CASCADE,
    source_hash     CHAR(64)     NOT NULL,
    status          VARCHAR(16)  NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'processing', 'done')),
    claim_token     UUID,
    attempts        INTEGER      NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    available_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    completed_at    TIMESTAMPTZ,
    last_error_code VARCHAR(48),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uq_user_memory_inputs_utterance_hash UNIQUE (utterance_id, source_hash),
    CHECK ((status = 'processing') = (claim_token IS NOT NULL))
);
