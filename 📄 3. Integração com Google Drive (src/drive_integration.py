## 📄 3. Integração com Google Drive (src/drive_integration.py)

import os
import json
from google.oauth2.credentials import Credentials
from google_auth_oauthlib.flow import Flow
from googleapiclient.discovery import build
from googleapiclient.http import MediaFileUpload

class DriveIntegration:
    def __init__(self, page):
        self.page = page
        self.creds_file = "google_drive_creds.json"
        self.token_file = "google_drive_token.json"
        self.SCOPES = ["https://www.googleapis.com/auth/drive.file"]

    def setup(self):
        """Configura a conexão com o Google Drive"""
        if os.path.exists(self.token_file):
            self.initialize_service()

    def initialize_service(self):
        try:
            creds = Credentials.from_authorized_user_file(self.token_file, self.SCOPES)
            self.service = build("drive", "v3", credentials=creds)
            return True
        except Exception as e:
            print(f"Erro ao inicializar o Drive: {e}")
            return False

    def create_backup(self):
        """Cria um backup no Google Drive"""
        if not hasattr(self, "service"):
            return False

        try:
            file_metadata = {
                "name": f"Backup_CadeMinhaGrana_{datetime.now().strftime('%Y%m%d')}.json",
                "mimeType": "application/json"
            }
            media = MediaFileUpload("finance_data.json", mimetype="application/json")
            self.service.files().create(
                body=file_metadata,
                media_body=media,
                fields="id"
            ).execute()
            return True
        except Exception as e:
            print(f"Erro no backup: {e}")
            return False
