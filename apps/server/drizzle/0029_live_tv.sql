ALTER TABLE "profile" ADD COLUMN "live_tv" boolean DEFAULT false NOT NULL;--> statement-breakpoint
ALTER TABLE "profile" ADD COLUMN "live_favorites" jsonb DEFAULT '[]'::jsonb NOT NULL;