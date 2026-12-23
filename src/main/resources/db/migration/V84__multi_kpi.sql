ALTER TABLE cooperation_proposal ADD COLUMN kpis jsonb;
ALTER TABLE collaboration ADD COLUMN committed_kpis jsonb;
ALTER TABLE campaign_outcome ADD COLUMN kpi_results jsonb,
  ADD COLUMN kpi_achievement_rate numeric(12,10) CHECK (kpi_achievement_rate BETWEEN 0 AND 1);
