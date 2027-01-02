CREATE TABLE "media_server_connection" (
	"id" uuid PRIMARY KEY DEFAULT gen_random_uuid() NOT NULL,
	"profile_id" uuid NOT NULL,
	"kind" text NOT NULL,
	"server_id" text NOT NULL,
	"name" text NOT NULL,
	"account_name" text NOT NULL,
	"credentials_encrypted" text NOT NULL,
	"listed_first" boolean DEFAULT false NOT NULL,
	"sync_progress" boolean DEFAULT true NOT NULL,
	"libraries" jsonb DEFAULT '[]'::jsonb NOT NULL,
	"synced_states" jsonb,
	"last_synced_at" timestamp with time zone,
	"last_error" text,
	"created_at" timestamp with time zone DEFAULT now() NOT NULL,
	CONSTRAINT "media_server_connection_kind_check" CHECK ("media_server_connection"."kind" in ('jellyfin', 'plex', 'emby', 'silo'))
);
--> statement-breakpoint
ALTER TABLE "media_server_connection" ADD CONSTRAINT "media_server_connection_profile_id_profile_id_fk" FOREIGN KEY ("profile_id") REFERENCES "public"."profile"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
CREATE UNIQUE INDEX "media_server_profile_server_idx" ON "media_server_connection" USING btree ("profile_id","kind","server_id");