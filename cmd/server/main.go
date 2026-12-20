package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"github.com/Fragmentaim/resume-review/internal/account"
	"github.com/Fragmentaim/resume-review/internal/httpapi"
	"github.com/Fragmentaim/resume-review/internal/ocr"
	"github.com/Fragmentaim/resume-review/internal/pagequeue"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/resume"
	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"github.com/joho/godotenv"
)

func main() {
	slog.SetDefault(slog.New(slog.NewJSONHandler(os.Stdout, nil)).With("service", "resume-review"))
	if err := run(); err != nil {
		slog.Error("服务启动失败", "error", err)
		os.Exit(1)
	}
}

func run() error {
	if err := godotenv.Load(); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	if len(os.Getenv("SESSION_SECRET")) < 32 {
		return errors.New("SESSION_SECRET 至少需要 32 个字符")
	}
	dsn := os.Getenv("DATABASE_URL")
	if dsn == "" {
		return errors.New("请配置 DATABASE_URL")
	}
	ctx, shutdown := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer shutdown()
	flush, err := telemetry.Setup(ctx)
	if err != nil {
		return err
	}
	defer func() {
		final, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := flush(final); err != nil {
			slog.Error("OTLP flush failed", "error", err)
		}
	}()
	db, err := postgres.Open(dsn)
	if err != nil {
		return err
	}
	store, err := render.New(env("DATA_DIR", "data"), os.Getenv("CHROME_PATH"))
	if err != nil {
		return err
	}
	sender, err := account.NewSMTPCodeSender(os.Getenv("SMTP_ADDR"), os.Getenv("SMTP_EMAIL"), os.Getenv("SMTP_PASSWORD"))
	if err != nil {
		return err
	}
	accounts := account.New(db, os.Getenv("SESSION_SECRET"), sender)
	resumes := resume.New(db)
	parser, err := ocr.NewPaddle(os.Getenv("PADDLEOCR_ACCESS_TOKEN"))
	if err != nil {
		return err
	}
	archive, err := telemetry.OpenArchive()
	if err != nil {
		return err
	}
	if archive != nil {
		defer func() {
			if err := archive.Close(); err != nil {
				slog.Error("SLS flush failed", "error", err)
			}
		}()
	}
	if err := resumes.ConfigureTeams(ctx, store, archive); err != nil {
		return err
	}
	pagesQueue := pagequeue.New(db, store, parser)
	workers, err := strconv.Atoi(env("WORKERS", "2"))
	if err != nil || workers < 1 || workers > 8 {
		return errors.New("WORKERS 应为 1–8 之间的整数")
	}
	secure, err := strconv.ParseBool(env("COOKIE_SECURE", "false"))
	if err != nil {
		return fmt.Errorf("COOKIE_SECURE: %w", err)
	}
	if err := pagesQueue.Start(ctx, workers, os.Getenv("AMQP_URL"), shutdown); err != nil {
		return err
	}
	server := http.Server{Addr: env("HTTP_ADDR", "127.0.0.1:8080"), Handler: httpapi.New(accounts, resumes, pagesQueue, store, archive, secure, env("WEB_DIR", "web/dist")),
		ReadHeaderTimeout: 10 * time.Second, ReadTimeout: 40 * time.Second, IdleTimeout: 65 * time.Second, MaxHeaderBytes: 32 << 10}
	stop := make(chan struct{})
	go func() {
		defer close(stop)
		<-ctx.Done()
		timeout, cancel := context.WithTimeout(context.Background(), 12*time.Second)
		defer cancel()
		_ = server.Shutdown(timeout)
	}()
	slog.Info("简历评审服务已启动", "address", server.Addr, "workers", workers)
	err = server.ListenAndServe()
	if errors.Is(err, http.ErrServerClosed) {
		<-stop
		pagesQueue.Wait()
		return nil
	}
	return err
}

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}
