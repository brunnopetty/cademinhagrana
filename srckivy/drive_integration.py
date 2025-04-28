except HttpError as e:
                logger.error(f"Erro HTTP ao enviar backup: {e}")
                Clock.schedule_once(lambda dt: callback(False, None))
            except Exception as e:
                logger.error(f"Erro geral ao enviar backup: {str(e)}")
                Clock.schedule_once(lambda dt: callback(False, None))

        threading.Thread(target=upload_thread, daemon=True).start()

    def baixar_backup(self, file_path, callback):
        """Baixa o último backup do Google Drive"""
        def download_thread():
            try:
                if not self.autenticado or not self.service:
                    logger.error("Não autenticado para baixar backup")
                    Clock.schedule_once(lambda dt: callback(False))
                    return

                # Encontra o arquivo mais recente
                results = self.service.files().list(
                    q=f"name='{os.path.basename(file_path)}'",
                    orderBy="modifiedTime desc",
                    pageSize=1,
                    fields="files(id, name, modifiedTime)"
                ).execute()

                items = results.get('files', [])
                if not items:
                    logger.error("Nenhum backup encontrado no Drive")
                    Clock.schedule_once(lambda dt: callback(False))
                    return False

                latest_file = items[0]
                request = self.service.files().get_media(fileId=latest_file['id'])

                # Salva o arquivo localmente
                with open(file_path, 'wb') as f:
                    f.write(request.execute())

                logger.info(f"Backup baixado: {latest_file['name']}")
                Clock.schedule_once(lambda dt: callback(True))
                return True

            except HttpError as e:
                logger.error(f"Erro HTTP ao baixar backup: {e}")
                Clock.schedule_once(lambda dt: callback(False))
            except Exception as e:
                logger.error(f"Erro geral ao baixar backup: {str(e)}")
                Clock.schedule_once(lambda dt: callback(False))

        threading.Thread(target=download_thread, daemon=True).start()

    def revogar_acesso(self):
        """Revoga todas as permissões do aplicativo"""
        try:
            if self.creds and self.creds.refresh_token:
                self.creds.revoke(Request())
                if os.path.exists(self.token_file):
                    os.remove(self.token_file)
                self.autenticado = False
                return True
            return False
        except Exception as e:
            logger.error(f"Erro ao revogar acesso: {str(e)}")
            return False
