-- Prérequis à maîtriser avant l'entretien : la liste est calculée à la demande (offre, comparaison, CV) ;
-- seule la progression cochée par l'utilisateur est enregistrée.
CREATE TABLE prep_progress (
    offer_id   uuid        NOT NULL REFERENCES job_offer (id) ON DELETE CASCADE,
    item_key   text        NOT NULL,
    done       boolean     NOT NULL DEFAULT false,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (offer_id, item_key)
);
