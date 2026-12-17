.PHONY: convert-github-app-key github-app-selection

convert-github-app-key:
	@if [ -z "$(KEY_FILE)" ]; then \
		echo "Usage: make convert-github-app-key KEY_FILE=/path/to/github-app-key.pem"; \
		exit 1; \
	fi
	@if [ ! -f "$(KEY_FILE)" ]; then \
		echo "Key file not found: $(KEY_FILE)" >&2; \
		exit 1; \
	fi
	@openssl pkey -in "$(KEY_FILE)" -check -noout >/dev/null
	@key_file='$(KEY_FILE)'; \
	stem="$$(printf '%s' "$$key_file" | sed -E 's/(\\.pem)+$$//I')"; \
	output="$${stem}.pkcs8.pem"; \
	openssl pkcs8 -topk8 -inform PEM -outform PEM \
		-in "$$key_file" -out "$$output" -nocrypt; \
	openssl pkey -in "$$output" -check -noout >/dev/null; \
	echo "Converted key: $$output"

github-app-selection:
	@if [ -z "$(REPOSITORIES)" ]; then \
		echo "Usage: make github-app-selection REPOSITORIES='<repo1,repo2>' CREDENTIAL_ID=<credential-id>"; \
		exit 1; \
	fi
	@if [ -z "$(CREDENTIAL_ID)" ]; then \
		echo "Usage: make github-app-selection REPOSITORIES='<repo1,repo2>' CREDENTIAL_ID=<credential-id>"; \
		exit 1; \
	fi
	@./gradlew -q githubAppSelection \
		-PrepositoryList="$(REPOSITORIES)" \
		-PcredentialId="$(CREDENTIAL_ID)"
